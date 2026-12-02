import type { ModelWorkbenchSummary } from "@/api/modelDeliveryStatusApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";

export const MAX_BATCH_SELECTION = 100;

export type ModelCatalogSortKey = "updatedAt,desc" | "updatedAt,asc" | "name,asc" | "name,desc";

export const DEFAULT_MODEL_CATALOG_SORT: ModelCatalogSortKey = "updatedAt,desc";

export const MODEL_CATALOG_SORT_OPTIONS: ReadonlyArray<{ value: ModelCatalogSortKey; label: string }> = [
	{ value: "updatedAt,desc", label: "最近更新优先" },
	{ value: "updatedAt,asc", label: "最早更新优先" },
	{ value: "name,asc", label: "名称 A→Z" },
	{ value: "name,desc", label: "名称 Z→A" },
];

export type BatchActionKind = "deploy" | "publish" | "delete";

export type BatchEligibilityContext = {
	canMaintain: boolean;
	canReleaseModels: boolean;
	canEdit: (modelId: string) => boolean;
	departmentLabel: (planId: string) => string;
	summaryByModel?: ReadonlyMap<string, ModelWorkbenchSummary>;
};

export type BatchSkippedItem = {
	model: ModelSpecView;
	code: string;
	reason: string;
};

export type BatchEligibilityResult = {
	action: BatchActionKind;
	totalSelected: number;
	eligible: ModelSpecView[];
	skipped: BatchSkippedItem[];
	targetPlanId: string | null;
};

export type ModelCheckboxState = {
	selectable: boolean;
	disabled: boolean;
	reason?: string;
};

const pad2 = (value: number) => (value < 10 ? `0${value}` : String(value));

export function formatCatalogUpdatedAt(value?: string | null): string {
	if (!value) return "—";
	const parsed = new Date(value);
	if (Number.isNaN(parsed.getTime())) return value;
	const year = parsed.getFullYear();
	const month = pad2(parsed.getMonth() + 1);
	const day = pad2(parsed.getDate());
	const hours = pad2(parsed.getHours());
	const minutes = pad2(parsed.getMinutes());
	return `${year}-${month}-${day} ${hours}:${minutes}`;
}

function parseTimestamp(value?: string | null): number | null {
	if (!value) return null;
	const time = Date.parse(value);
	return Number.isNaN(time) ? null : time;
}

export function compareCatalogEntriesBySort(
	left: { id: string; name: string; updatedAt?: string | null },
	right: { id: string; name: string; updatedAt?: string | null },
	sort: ModelCatalogSortKey,
): number {
	const leftName = (left.name || "").toLowerCase();
	const rightName = (right.name || "").toLowerCase();
	if (sort === "name,asc") {
		const nameCmp = leftName.localeCompare(rightName, "zh-CN");
		return nameCmp !== 0 ? nameCmp : left.id.localeCompare(right.id);
	}
	if (sort === "name,desc") {
		const nameCmp = rightName.localeCompare(leftName, "zh-CN");
		return nameCmp !== 0 ? nameCmp : left.id.localeCompare(right.id);
	}
	const leftTime = parseTimestamp(left.updatedAt);
	const rightTime = parseTimestamp(right.updatedAt);
	if (leftTime === null && rightTime !== null) return 1;
	if (leftTime !== null && rightTime === null) return -1;
	if (leftTime !== null && rightTime !== null && leftTime !== rightTime) {
		return sort === "updatedAt,asc" ? leftTime - rightTime : rightTime - leftTime;
	}
	const nameCmp = leftName.localeCompare(rightName, "zh-CN");
	return nameCmp !== 0 ? nameCmp : left.id.localeCompare(right.id);
}

/**
 * Per-action checkbox eligibility (S3/T01):
 * A row is selectable if at least one batch action (delete / deploy / publish) is permitted for the model.
 * Cross-department selection is permitted at checkbox level so users can batch-delete across departments,
 * while same-department rules are enforced explicitly when executing batch structure deployment.
 */
export function getModelCheckboxState(
	model: ModelSpecView | null,
	selectedIds: ReadonlySet<string>,
	context: BatchEligibilityContext,
): ModelCheckboxState {
	if (!model) {
		return { selectable: false, disabled: true, reason: "仅支持勾选模型表" };
	}
	if (!context.canMaintain) {
		return { selectable: false, disabled: true, reason: "当前账号无建模维护权限" };
	}
	if (!context.canEdit(model.id)) {
		return { selectable: false, disabled: true, reason: "当前账号无该模型的编辑权限" };
	}
	if (model.compatibilityMode !== "CANONICAL") {
		return { selectable: false, disabled: true, reason: "历史只读模型暂不支持批量操作" };
	}
	const selected = selectedIds.has(model.id);
	if (!selected && selectedIds.size >= MAX_BATCH_SELECTION) {
		return { selectable: true, disabled: true, reason: `一次最多选择 ${MAX_BATCH_SELECTION} 个模型` };
	}
	return { selectable: true, disabled: false };
}

function dedupeModels(models: ModelSpecView[]): ModelSpecView[] {
	const seen = new Set<string>();
	const unique: ModelSpecView[] = [];
	for (const model of models) {
		if (!seen.has(model.id)) {
			seen.add(model.id);
			unique.push(model);
		}
	}
	return unique;
}

export function evaluateBatchActionEligibility(
	action: BatchActionKind,
	selectedModels: ModelSpecView[],
	context: BatchEligibilityContext,
): BatchEligibilityResult {
	const models = dedupeModels(selectedModels);
	const eligible: ModelSpecView[] = [];
	const skipped: BatchSkippedItem[] = [];
	let targetPlanId: string | null = null;

	for (const model of models) {
		if (!context.canMaintain) {
			skipped.push({ model, code: "NO_MAINTAIN_PERMISSION", reason: "当前账号无建模维护权限" });
			continue;
		}
		if (action !== "delete" && !context.canReleaseModels) {
			skipped.push({
				model,
				code: "NO_RELEASE_PERMISSION",
				reason: action === "deploy" ? "当前账号没有发布职责，不能部署结构" : "当前账号没有发布职责，不能发布版本",
			});
			continue;
		}
		if (!context.canEdit(model.id)) {
			skipped.push({ model, code: "NO_EDIT_PERMISSION", reason: "当前账号无该模型的编辑权限" });
			continue;
		}
		if (model.compatibilityMode !== "CANONICAL") {
			skipped.push({
				model,
				code: "LEGACY_READONLY",
				reason:
					action === "delete"
						? "历史只读模型暂不支持直接删除"
						: action === "deploy"
							? "历史只读模型不能部署结构"
							: "历史只读模型不能发布版本",
			});
			continue;
		}

		if (action === "delete") {
			eligible.push(model);
			continue;
		}

		if (!model.planId) {
			skipped.push({
				model,
				code: "PLAN_REQUIRED",
				reason: action === "deploy" ? "尚未归属建模规划，请先保存归属后再部署" : "尚未归属建模规划，不能发布版本",
			});
			continue;
		}

		if (action === "deploy") {
			if (targetPlanId === null) {
				targetPlanId = model.planId;
			} else if (model.planId !== targetPlanId) {
				skipped.push({
					model,
					code: "CROSS_DEPARTMENT",
					reason: `属于「${context.departmentLabel(model.planId)}」，批量部署仅支持同一部门/规划（当前批次：「${context.departmentLabel(targetPlanId)}」）`,
				});
				continue;
			}
			eligible.push(model);
			continue;
		}

		// action === "publish"
		const summary = context.summaryByModel?.get(model.id);
		if (!summary) {
			skipped.push({
				model,
				code: "SUMMARY_PENDING",
				reason: "构建就绪状态尚未加载（待核查），请切换至对应分页核查或刷新后再发布",
			});
			continue;
		}
		if (summary.readState === "FAILED") {
			skipped.push({ model, code: "SUMMARY_UNAVAILABLE", reason: "状态读取失败，请刷新后再发布" });
			continue;
		}
		const progressState = summary.progress?.state;
		if (progressState === "PROCESSING") {
			skipped.push({ model, code: "BUILD_IN_PROGRESS", reason: "模型正在构建中，请等待构建完成后再发布" });
			continue;
		}
		if (progressState === "NEEDS_ATTENTION") {
			skipped.push({ model, code: "BUILD_FAILED", reason: "当前构建失败或需处理，请先修复后再发布" });
			continue;
		}
		if (progressState === "NOT_READY") {
			skipped.push({ model, code: "STRUCTURE_NOT_READY", reason: "表结构尚未构建完成，请先执行“批量部署结构”" });
			continue;
		}
		if (progressState !== "READY") {
			skipped.push({
				model,
				code: "SUMMARY_PENDING",
				reason: "模型构建就绪状态待核查，请刷新确认就绪后再发布",
			});
			continue;
		}
		eligible.push(model);
	}

	return {
		action,
		totalSelected: models.length,
		eligible,
		skipped,
		targetPlanId,
	};
}

export function formatBatchSkippedTooltip(result: BatchEligibilityResult): string | undefined {
	if (!result.totalSelected) return undefined;
	if (!result.skipped.length) return undefined;
	const uniqueReasons = Array.from(new Set(result.skipped.map((item) => item.reason)));
	if (result.eligible.length === 0 && uniqueReasons.length === 1) {
		return uniqueReasons[0];
	}
	const preview = result.skipped
		.slice(0, 3)
		.map((item) => `${item.model.name}（${item.reason}）`)
		.join("；");
	const suffix = result.skipped.length > 3 ? ` 等 ${result.skipped.length} 项` : "";
	return `已选 ${result.totalSelected} 个，可执行 ${result.eligible.length} 个，跳过 ${result.skipped.length} 个：${preview}${suffix}`;
}

/**
 * Orders models so downstream dependents are deleted before any selected upstream model they reference.
 * Preserves relative order for independent models and stays cycle-safe.
 */
export function orderModelsForDeletion(models: ModelSpecView[]): ModelSpecView[] {
	const unique = dedupeModels(models);
	const byId = new Map<string, ModelSpecView>();
	for (const model of unique) byId.set(model.id, model);

	// dependentsOf.get(upstreamId) = list of selected downstream model ids referencing upstreamId
	const dependentsCount = new Map<string, number>();
	const upstreamsOf = new Map<string, string[]>();
	for (const model of unique) {
		dependentsCount.set(model.id, 0);
		upstreamsOf.set(model.id, []);
	}
	for (const model of unique) {
		const refs = [...(model.dependsOn || []), ...(model.dimensionRefs || [])];
		const seenUpstream = new Set<string>();
		for (const ref of refs) {
			if (!ref?.modelSpecId || ref.modelSpecId === model.id || !byId.has(ref.modelSpecId)) continue;
			if (seenUpstream.has(ref.modelSpecId)) continue;
			seenUpstream.add(ref.modelSpecId);
			upstreamsOf.get(model.id)!.push(ref.modelSpecId);
			dependentsCount.set(ref.modelSpecId, (dependentsCount.get(ref.modelSpecId) || 0) + 1);
		}
	}

	// Kahn's algorithm starting with models that have zero selected dependents (leaves / downstream first).
	const queue: ModelSpecView[] = [];
	for (const model of unique) {
		if ((dependentsCount.get(model.id) || 0) === 0) queue.push(model);
	}
	const ordered: ModelSpecView[] = [];
	const visited = new Set<string>();
	while (queue.length > 0) {
		const current = queue.shift()!;
		if (visited.has(current.id)) continue;
		visited.add(current.id);
		ordered.push(current);
		for (const upstreamId of upstreamsOf.get(current.id) || []) {
			const nextCount = (dependentsCount.get(upstreamId) || 1) - 1;
			dependentsCount.set(upstreamId, nextCount);
			if (nextCount === 0) {
				const upstream = byId.get(upstreamId);
				if (upstream) queue.push(upstream);
			}
		}
	}
	// Cycle fallback: append any remaining models in original order.
	for (const model of unique) {
		if (!visited.has(model.id)) ordered.push(model);
	}
	return ordered;
}
