import type { ModelSpecImportChangeSummary } from "@/api/modelSpecImportApi";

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
	if (summary.fieldsOtherwiseChanged?.length) lines.push(`字段说明或角色变化：${summary.fieldsOtherwiseChanged.join("、")}`);
	if (summary.implementationChanged) lines.push("加工逻辑（SQL、宏或配置）已变化");
	return lines;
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
