import type {
	ModelSpecImportChangeSummary,
	ModelSpecImportFieldResolution,
	ModelSpecImportPreview,
} from "@/api/modelSpecImportApi";

const ATTRIBUTE_LABELS: Record<string, string> = {
	name: "名称",
	description: "描述",
	modelType: "模型类型",
	layer: "分层",
	warehouseLayerCode: "数仓分层",
	materialization: "物化方式",
	domainId: "数据域",
	businessProcessId: "业务过程",
	dataMartId: "数据集市",
	subjectDomainId: "主题域",
	grain: "粒度",
	factShape: "事实形态",
	timeSemantics: "时间语义",
	sourceRefs: "来源",
	dependsOn: "依赖",
	dimensionRefs: "维度引用",
	standardBindings: "数据标准绑定",
};

/** S106 F5-T01: one line per kind of change, for the re-import preview table. */
export function changeSummaryLines(summary: ModelSpecImportChangeSummary | null | undefined): string[] {
	if (!summary) return [];
	const lines: string[] = [];
	if (summary.attributes?.length) {
		lines.push(`属性：${summary.attributes.map((key) => ATTRIBUTE_LABELS[key] || key).join("、")}`);
	}
	if (summary.fieldsAdded?.length) lines.push(`新增字段：${summary.fieldsAdded.join("、")}`);
	if (summary.fieldsRemoved?.length) lines.push(`删除字段：${summary.fieldsRemoved.join("、")}`);
	if (summary.fieldTypesChanged?.length) {
		lines.push(
			`类型变化：${summary.fieldTypesChanged
				.map((change) => `${change.name} ${change.from || "?"}→${change.to || "?"}`)
				.join("、")}`,
		);
	}
	if (summary.fieldsOtherwiseChanged?.length)
		lines.push(`字段说明或角色变化：${summary.fieldsOtherwiseChanged.join("、")}`);
	if (summary.implementationChanged) lines.push("加工逻辑（SQL、宏或配置）已变化");
	if (summary.downstream?.total) {
		const published = summary.downstream.models
			.filter((model) => model.status === "PUBLISHED")
			.map((model) => model.name);
		const names = summary.downstream.models.map((model) => model.name);
		lines.push(
			`下游可能受影响：${summary.downstream.total} 个模型依赖本模型${names.length ? `（${names.slice(0, 10).join("、")}${names.length > 10 ? " 等" : ""}）` : ""}` +
				(published.length ? `，其中已发布 ${published.length} 个` : "") +
				(summary.downstream.otherPlans ? `，另有 ${summary.downstream.otherPlans} 个在其他规划` : ""),
		);
	}
    const downstream = summary.downstream;
    if (downstream?.assetTotal) {
        const names = (downstream.assets || []).slice(0, 10).map((asset) => asset.name);
        lines.push("下游资产可能受影响：" + downstream.assetTotal + " 个数据集或大屏" +
            (names.length ? "（" + names.join("、") + ((downstream.assets?.length || 0) > 10 || downstream.assetsTruncated ? " 等" : "") + "）" : "") +
            (downstream.hiddenAssets ? "，另有 " + downstream.hiddenAssets + " 个资产需相关负责人核查" : ""));
    }
    if (downstream?.assetCheck === "UNAVAILABLE" || downstream?.assetCheck === "INCOMPLETE") {
        lines.push("下游资产核对尚未完成，请在资产目录中继续核查依赖影响。");
    }
    if (downstream?.modelsTruncated) lines.push("下游模型清单达到展示上限，请继续核查其他依赖模型。");
	return lines;
}

const GOVERNANCE_LABELS: Record<string, string> = {
	...ATTRIBUTE_LABELS,
	businessName: "业务名称",
	businessDefinition: "业务定义",
	businessActivityRef: "业务活动",
	consumptionScenario: "消费场景",
	generationStrategy: "生成策略",
};
const FIELD_ATTRIBUTE_LABELS: Record<string, string> = {
	displayName: "显示名",
	role: "角色",
	securityLevel: "密级",
	dimensionAttributeCode: "维度属性",
};

/** S106 F5-T02: "fields.amount.displayName" reads as "字段 amount 的显示名". */
export function governanceConflictLabel(path: string): string {
	if (path.startsWith("fields.")) {
		const attribute = path.slice(path.lastIndexOf(".") + 1);
		const field = path.slice("fields.".length, path.lastIndexOf("."));
		return `字段 ${field} 的${FIELD_ATTRIBUTE_LABELS[attribute] || attribute}`;
	}
	return GOVERNANCE_LABELS[path] || path;
}

export function governanceValue(value: unknown): string {
	if (value === null || value === undefined || value === "") return "（空）";
	const text = typeof value === "string" ? value : JSON.stringify(value);
	return text.length > 60 ? `${text.slice(0, 57)}…` : text;
}

export type FieldResolutions = Record<string, Record<string, ModelSpecImportFieldResolution>>;

/** The choices a preview was computed with, so the wizard starts from what the server applied. */
export function fieldResolutionsFromPreview(
	preview: Pick<ModelSpecImportPreview, "items"> | null | undefined,
): FieldResolutions {
	const result: FieldResolutions = {};
	for (const item of preview?.items || []) {
		for (const conflict of item.changeSummary?.governanceConflicts || []) {
			result[item.dbtUniqueId] = { ...(result[item.dbtUniqueId] || {}), [conflict.path]: conflict.resolution };
		}
	}
	return result;
}

export function fieldResolutionRequests(resolutions: FieldResolutions) {
	return Object.entries(resolutions).flatMap(([dbtUniqueId, paths]) =>
		Object.entries(paths).map(([path, resolution]) => ({ dbtUniqueId, path, resolution })),
	);
}

/** True when a choice differs from what the current preview was computed with, so a new preview is needed. */
export function fieldResolutionsChanged(
	preview: ModelSpecImportPreview | null | undefined,
	resolutions: FieldResolutions,
) {
	const applied = fieldResolutionsFromPreview(preview);
	return Object.entries(resolutions).some(([id, paths]) =>
		Object.entries(paths).some(([path, resolution]) => (applied[id]?.[path] || "KEEP_CURRENT") !== resolution),
	);
}

/** Items worth reviewing on re-import: everything except unchanged (SKIP) models. */
export const isReviewableAction = (action: string) => action !== "SKIP";

/** S106 F6-T01: models this import created or updated, handed to the existing batch build dialog. */
export function importedModelIdsForBuild(items: Array<{ status: string; modelSpecId?: string | null }>): string[] {
	return Array.from(
		new Set(
			items
				.filter((item) => (item.status === "CREATED" || item.status === "UPDATED") && item.modelSpecId)
				.map((item) => item.modelSpecId as string),
		),
	);
}
