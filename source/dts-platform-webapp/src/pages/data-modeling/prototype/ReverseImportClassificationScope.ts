import type { DbtArchiveInspection, ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";

type Model = DbtArchiveInspection["package"]["models"][number];
type Effective = Record<string, ModelSpecImportSemanticOverride>;
const GROUPS: Array<{
	prefix: string;
	label: string;
	value: (model: Model, effective: Effective) => string | undefined;
}> = [
	{
		prefix: "layer:",
		label: "分层",
		value: (model, effective) => effective[model.dbtUniqueId]?.layer || model.semantics?.layer || undefined,
	},
	{ prefix: "domain:", label: "数据域键", value: (model) => model.semantics?.domainCode || undefined },
	{
		prefix: "businessProcess:",
		label: "业务过程键",
		value: (model) => model.semantics?.groupKeys?.businessProcessKey || undefined,
	},
	{ prefix: "dataMart:", label: "数据集市键", value: (model) => model.semantics?.groupKeys?.dataMartKey || undefined },
	{
		prefix: "subjectDomain:",
		label: "主题域键",
		value: (model) => model.semantics?.groupKeys?.subjectDomainKey || undefined,
	},
	{
		prefix: "dimensionDefinition:",
		label: "维度定义键",
		value: (model) => model.semantics?.dimensionDefinitionCode || undefined,
	},
];
export function classificationGroups(inspection: DbtArchiveInspection, effective: Effective) {
	const result = new Map<string, string>();
	for (const group of GROUPS)
		for (const model of inspection.package.models) {
			const value = group.value(model, effective)?.trim();
			if (value) result.set(group.prefix + value, `${group.label} ${value}`);
		}
	return Array.from(result, ([value, label]) => ({ value, label }));
}
export function classificationScope(
	inspection: DbtArchiveInspection,
	effective: Effective,
	selected: string[],
	group: string,
): DbtArchiveInspection {
	const selectedIds = new Set(selected);
	const definition = GROUPS.find((value) => group.startsWith(value.prefix));
	return {
		...inspection,
		package: {
			...inspection.package,
			models: inspection.package.models.filter(
				(model) =>
					selectedIds.has(model.dbtUniqueId) &&
					(!group ||
						Boolean(
							definition && definition.value(model, effective)?.trim() === group.slice(definition.prefix.length),
						)),
			),
		},
	};
}
