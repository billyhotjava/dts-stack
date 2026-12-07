import type {
	ModelImplementationCapabilities,
	ModelImplementationDeduplication,
} from "@/features/modeling/contracts/modelImplementationContract";
import { fieldExpressionIssue } from "./modelFieldExpressions";
import { pipelineIssue } from "./modelTransformPipeline";
import type { ModelSpecDraft } from "./modelWorkbenchService";

export const deduplicationFromSettings = (
	settings?: Record<string, unknown>,
): ModelImplementationDeduplication | null => {
	const rule = settings?.deduplication;
	if (rule == null) return null;
	const candidate = rule as ModelImplementationDeduplication;
	if (!Array.isArray(candidate.orderBy) || !Array.isArray(candidate.tieBreakers))
		throw new Error("已保存的去重排序格式无效，请核对模型实现");
	return { orderBy: candidate.orderBy.map((row) => ({ ...row })), tieBreakers: [...candidate.tieBreakers] };
};

export const deduplicationIssue = (draft: ModelSpecDraft): string | null => {
	const rule = draft.deduplication;
	if (!rule) return null;
	if (!draft.deduplicateBy.length || draft.aggregations.length) return "指定去重排序需要去重键，且不能同时启用聚合";
	if (!rule.orderBy.length || rule.orderBy.length > 8 || !rule.tieBreakers.length || rule.tieBreakers.length > 8)
		return "请配置1至8个业务排序字段及1至8个稳定排序字段";
	const fields = new Set(draft.fields.map((field) => field.name));
	const seen = new Set<string>();
	for (const row of rule.orderBy) {
		if (
			!fields.has(row.field) ||
			seen.has(row.field) ||
			!["ASC", "DESC"].includes(row.direction) ||
			!["FIRST", "LAST"].includes(row.nulls)
		)
			return "去重排序字段须存在、不重复，且排序方向和空值位置有效";
		seen.add(row.field);
	}
	for (const field of rule.tieBreakers) {
		if (!fields.has(field) || seen.has(field) || draft.deduplicateBy.includes(field))
			return "稳定排序字段须存在，且不能与业务排序字段或去重键重复";
		seen.add(field);
	}
	return null;
};

export const renameDeduplicationField = (
	rule: ModelImplementationDeduplication | null | undefined,
	oldName: string,
	nextName: string,
) =>
	rule
		? {
				orderBy: rule.orderBy.map((row) => ({ ...row, field: row.field === oldName ? nextName : row.field })),
				tieBreakers: rule.tieBreakers.map((field) => (field === oldName ? nextName : field)),
			}
		: rule;

export const draftProcessingSettings = (draft: ModelSpecDraft): Record<string, unknown> => ({
	...(draft.pipeline
		? { pipeline: draft.pipeline }
		: {
				...(draft.fieldExpressions ? { fieldExpressions: draft.fieldExpressions } : {}),
				...(Object.keys(draft.casts).length ? { casts: draft.casts } : {}),
				...(draft.filters.length ? { filters: draft.filters } : {}),
				...(draft.deduplicateBy.length ? { deduplicateBy: draft.deduplicateBy } : {}),
				...(draft.deduplication ? { deduplication: draft.deduplication } : {}),
				...(draft.joins.length ? { joins: draft.joins } : {}),
				...(draft.groupBy.length ? { groupBy: draft.groupBy } : {}),
				...(draft.aggregations.length ? { aggregations: draft.aggregations } : {}),
			}),
	...(draft.relationshipIntents !== undefined ? { relationshipIntents: draft.relationshipIntents } : {}),
});

export const modelTransformationSettings = (
	draft: ModelSpecDraft,
	previous: Record<string, unknown>,
	capabilities?: ModelImplementationCapabilities,
): Record<string, unknown> => {
	const controlled = new Set([
		"pipeline",
		"casts",
		"fieldExpressions",
		"relationshipIntents",
		"deduplicateBy",
		"dedupBy",
		"deduplication",
		"filters",
		"joins",
		"groupBy",
		"aggregations",
	]);
	if (draft.pipeline && capabilities && !capabilities.settingKeys.includes("pipeline"))
		throw new Error("当前执行目标尚不支持多步骤加工，已保留配置");
	if (draft.relationshipIntents?.length && capabilities && !capabilities.settingKeys.includes("relationshipIntents"))
		throw new Error("当前执行目标尚不支持关系检测意图，已保留配置");
	const graphIssue = draft.pipeline ? pipelineIssue(draft) : null;
	if (graphIssue) throw new Error(graphIssue);
	if (draft.deduplication && capabilities && !capabilities.settingKeys.includes("deduplication"))
		throw new Error("当前执行目标不支持已配置的去重排序，请先调整配置");
	if (draft.fieldExpressions && capabilities && !capabilities.settingKeys.includes("fieldExpressions"))
		throw new Error("当前执行目标不支持已配置的字段清洗，请先调整配置");
	const cleaningIssue = draft.pipeline ? null : fieldExpressionIssue(draft);
	if (cleaningIssue) throw new Error(cleaningIssue);
	const issue = draft.pipeline ? null : deduplicationIssue(draft);
	if (issue) throw new Error(issue);
	const schemaOnly = draft.implementationInputMode === "GENERATED" && draft.generationStrategyType === "SCHEMA_ONLY";
	const retained = schemaOnly
		? {}
		: Object.fromEntries(
				Object.entries(previous).filter(
					([key]) => !controlled.has(key) && (!capabilities || capabilities.settingKeys.includes(key)),
				),
			);
	const processing = draftProcessingSettings(draft);
	if (Array.isArray(processing.relationshipIntents) && processing.relationshipIntents.length === 0) {
		delete processing.relationshipIntents;
	}
	return {
		...retained,
		targetPhysicalName: draft.physicalName.trim(),
		loadStrategy: draft.loadStrategy,
		partitionFields: draft.partitionFields
			.split(/[,，]/)
			.map((field) => field.trim())
			.filter(Boolean),
		...processing,
	};
};
