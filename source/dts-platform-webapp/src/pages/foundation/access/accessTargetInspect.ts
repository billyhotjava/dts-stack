import type { IngestionTargetInspectItem, IngestionTargetInspectResponse } from "@/api/ingestion";
import type { AccessKind, AccessPlanFormValues, IndependentFileTarget } from "./accessPlan.types";

export type TargetInspectVerdict =
	| {
			decision: "allow";
			skipped: boolean;
			notice?: string;
	  }
	| {
			decision: "info";
			items: IngestionTargetInspectItem[];
			notice: string;
	  }
	| {
			decision: "confirm";
			title: string;
			summary: string;
			items: IngestionTargetInspectItem[];
			independentFileTarget?: IndependentFileTarget;
	  }
	| {
			decision: "block";
			items: IngestionTargetInspectItem[];
			message: string;
	  };

const isForbiddenItem = (item: IngestionTargetInspectItem) => {
	if (item.forbidden) return true;
	const category = String(item.category || "").trim().toUpperCase();
	return category === "MODEL_DERIVED" || category === "SYSTEM_INTERNAL";
};

const formatRelatedTaskLabels = (item: IngestionTargetInspectItem) =>
	(item.relatedTasks || [])
		.map((task) => task.displayLabel || task.taskName || `任务 #${task.taskId}`)
		.filter(Boolean);

const formatDownstreamLabels = (item: IngestionTargetInspectItem) =>
	(item.downstreamModels || [])
		.map((model) => (model.layer ? `${model.modelName}（${model.layer}）` : model.modelName))
		.filter(Boolean);

/**
 * Translate /api/ingestion/targets/inspect into save behavior:
 * - inspectionSkipped -> block file recreation, allow other modes with a notice
 * - forbidden / MODEL_DERIVED / incompatible API table -> block with clear reason
 * - destructive overwrite (recreate_existing or database full_refresh on existing table) -> require explicit confirm modal
 * - new file task with per-task replace on an existing table -> confirm that previous data stays
 * - other existing table / shared writers -> show info notice and save directly
 */
export function evaluateTargetInspection(
	response: IngestionTargetInspectResponse | null | undefined,
	context: {
		kind: AccessKind;
		syncMode?: AccessPlanFormValues["syncMode"];
		fileLandingMode?: AccessPlanFormValues["fileLandingMode"];
		fileLoadMode?: AccessPlanFormValues["fileLoadMode"];
		newFileTarget?: IndependentFileTarget;
	},
): TargetInspectVerdict {
	const isFileRecreate = context.kind === "file" && context.fileLandingMode === "recreate_existing";
	const items = Array.isArray(response?.items) ? response.items : [];
	if (!response || response.inspectionSkipped) {
		if (isFileRecreate) {
			return { decision: "block", items, message: "暂时无法检查目标原表，不能全量重建。请稍后重试。" };
		}
		return {
			decision: "allow",
			skipped: true,
			notice: "目标库暂不可达，已跳过目标表预检；任务将直接保存并在执行时核验目标表。",
		};
	}

	const forbiddenItems = items.filter(isForbiddenItem);
	if (forbiddenItems.length) {
		const details = forbiddenItems
			.slice(0, 3)
			.map(
				(item) =>
					`${item.target}（${item.forbiddenReason || "该表由模型构建产生或属系统内部表，不能作为接入落地目标"}）`,
			)
			.join("；");
		const suffix = forbiddenItems.length > 3 ? ` 等 ${forbiddenItems.length} 张表` : "";
		return {
			decision: "block",
			items: forbiddenItems,
			message: `以下目标表不可作为接入落地目标：${details}${suffix}。请更换表名后重试。`,
		};
	}

	if (context.kind === "api") {
		const incompatibleApi = items.filter((item) => item.exists && item.hasApiRawColumns === false);
		if (incompatibleApi.length) {
			const targets = incompatibleApi.map((item) => item.target).join("、");
			return {
				decision: "block",
				items: incompatibleApi,
				message: `已有目标表 ${targets} 缺少 API 原始表核心列（如 _dts_raw_record），无法作为 API 接入目标，请更换表名。`,
			};
		}
	}

	const existingItems = items.filter((item) => item.exists);
	if (isFileRecreate && !existingItems.length) {
		return { decision: "block", items, message: "目标原表不存在，无法全量重建。请重新选择已有湖表。" };
	}
	const sharedItems = items.filter(
		(item) =>
			item.exists || (item.relatedTasks && item.relatedTasks.length > 0) || (item.activeExecutions && item.activeExecutions.length > 0),
	);

	const isDbFullRefresh = context.kind === "database" && (context.syncMode || "full_refresh") === "full_refresh";

	if (existingItems.length && (isFileRecreate || isDbFullRefresh)) {
		const title = isFileRecreate ? "确认全量重建已有目标表" : "确认全量刷新已有目标表";
		const hasSharedWriters = existingItems.some((item) => (item.relatedTasks?.length || 0) > 0);
		const summary = isFileRecreate
			? "先将文件写入临时表并校验。通过后重建原表及平台确认可恢复的下游 STG 视图。本次文件将替换原表全部数据，包括其他任务写入的记录。遇到无法恢复的依赖对象或执行失败时，原表、数据和视图都会保留。"
			: hasSharedWriters
				? "所选目标表已存在且存在其他接入任务。全量刷新在共用表上将仅按本任务标识（_dts_task_id）替换本任务写入的数据，单任务独占表将执行整表替换。请确认受影响任务与下游模型。"
				: "所选目标表已存在，全量刷新将在执行时替换该表当前数据。请核对以下受影响范围后确认保存。";
		return {
			decision: "confirm",
			title,
			summary,
			items: existingItems,
		};
	}

	if (
		existingItems.length &&
		context.kind === "file" &&
		context.newFileTarget &&
		(context.fileLoadMode || "replace") === "replace"
	) {
		return {
			decision: "confirm",
			title: "确认新任务写入已有表",
			summary:
				"新任务作为独立来源写入，目标表中的原有数据会保留。与旧批次重叠的记录可能重复。若要更新原任务的数据，请取消并在原任务详情点击「上传新文件」。原任务已删除时，请先核对旧批次归属。",
			items: existingItems,
			independentFileTarget: context.newFileTarget,
		};
	}

	if (sharedItems.length) {
		const preview = sharedItems
			.slice(0, 3)
			.map((item) => {
				const related = formatRelatedTaskLabels(item);
				const downstream = formatDownstreamLabels(item);
				const notes: string[] = [];
				if (related.length) notes.push(`关联任务：${related.slice(0, 3).join("、")}`);
				if (downstream.length) notes.push(`下游模型：${downstream.slice(0, 3).join("、")}`);
				return notes.length ? `${item.target}（${notes.join("；")}）` : item.target;
			})
			.join("；");
		const suffix = sharedItems.length > 3 ? ` 等 ${sharedItems.length} 张表` : "";
		return {
			decision: "info",
			items: sharedItems,
			notice: `目标表已存在或存在关联任务：${preview}${suffix}。本次将以兼容模式写入，不清空其他任务数据。`,
		};
	}

	return { decision: "allow", skipped: false };
}
