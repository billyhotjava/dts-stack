import type { DbtArchiveInspection, ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import { classificationRank } from "@/utils/classification";
import type { ImportBatchDefaults } from "./ReverseImportBatchSettings";
import type { ImportClassificationFloors } from "./ReverseImportFieldLevelPlan";
import {
	changedImportSecurityFields,
	columnFromSecurityField,
	columnSecurityField,
} from "./ReverseImportFieldSecurity";
import type { DomainSecurityLevels, ImportKeyMappings } from "./ReverseImportKeyMappings";
import { importLevelFloor, packageClassificationFloor } from "./ReverseImportPackageMetadata";

export type ImportField = Exclude<keyof ModelSpecImportSemanticOverride, "modelUniqueId">;
export type ImportCustomField = ImportField | `fieldSecurity:${string}`;
export type ImportCustomFields = Record<string, ImportCustomField[]>;
export type ImportModel = DbtArchiveInspection["package"]["models"][number];
export const IMPORT_FIELDS: ImportField[] = [
    "domainId",
    "dimensionDefinitionId",
	"businessName",
	"businessDefinition",
	"modelType",
	"layer",
	"grain",
	"businessKeys",
	"businessProcessId",
	"dataMartId",
	"subjectDomainId",
	"standardBindings",
	"fieldRoles",
	"consumptionScenarios",
];
export const IMPORT_FIELD_LABELS = {
    domainId: "数据域",
	businessName: "业务名称",
	modelType: "模型类型",
	layer: "目标分层",
	grain: "粒度说明",
	businessKeys: "业务主键",
	businessProcessId: "业务过程",
	dataMartId: "数据集市",
	subjectDomainId: "主题域",
	standardBindings: "发布密级",
} as const;
export type ImportBulkField = keyof typeof IMPORT_FIELD_LABELS;
export const VALUE_SOURCE_LABELS = {
	ITEM_OVERRIDE: "单项设置",
	KEY_MAPPING: "按键确认",
	BATCH_DEFAULT: "整包设置",
	PACKAGE_META: "包内声明",
	DIRECTORY_RULE: "目录规则",
	UPSTREAM_FLOOR: "上游封存",
	UNSET: "尚未设置",
} as const;
export type ImportValueSource = keyof typeof VALUE_SOURCE_LABELS;
export type ImportValueSourceContext = {
	customFields?: ImportCustomFields;
	defaults: ImportBatchDefaults;
	keyMappings?: ImportKeyMappings;
	domainLevels?: DomainSecurityLevels;
	/** Highest sealed upstream level per model, when known. */
	classificationFloors?: ImportClassificationFloors;
};

export function changedImportFields(
	before: ModelSpecImportSemanticOverride | undefined,
	after: ModelSpecImportSemanticOverride,
): ImportCustomField[] {
	return IMPORT_FIELDS.flatMap<ImportCustomField>((field) => {
		if (field === "standardBindings") return changedImportSecurityFields(before, after);
		const value = (item: ModelSpecImportSemanticOverride | undefined) =>
			field === "grain"
				? item?.grain?.statement
				: field === "businessKeys"
					? (item?.businessKeys ?? item?.grain?.keys)
					: item?.[field];
		return JSON.stringify(value(before)) !== JSON.stringify(value(after)) ? [field] : [];
	});
}

/** Only changed cells become overrides. Clearing a property resumes inheritance rather than sending an unrepresentable null override. */
export function trackImportFieldChanges(
	current: ImportCustomFields,
	before: Record<string, ModelSpecImportSemanticOverride>,
	changes: Record<string, ModelSpecImportSemanticOverride>,
	force: ImportField[] = [],
): ImportCustomFields {
	const result = { ...current };
	for (const [id, next] of Object.entries(changes)) {
		const fields = new Set(current[id] || []);
		const forced = force.flatMap<ImportCustomField>((field) =>
			field === "standardBindings"
				? (next.standardBindings || []).map((binding) => columnSecurityField(binding.fieldName))
				: [field],
		);
		for (const field of new Set([...changedImportFields(before[id], next), ...forced])) {
			const column = columnFromSecurityField(field);
			const value =
				column === null
					? next[field as ImportField]
					: next.standardBindings?.find((binding) => binding.fieldName === column)?.securityLevel;
			if (value === undefined || (column !== null && value === "")) fields.delete(field);
			else fields.add(field);
		}
		if (fields.size) result[id] = [...fields];
		else delete result[id];
	}
	return result;
}

export function restoreImportInheritance(
	current: ImportCustomFields,
	ids: string[],
	fields?: ImportField[],
): ImportCustomFields {
	const result = { ...current };
	for (const id of ids) {
		const kept = fields
			? (current[id] || []).filter(
					(field) =>
						!fields.includes(field as ImportField) &&
						!(fields.includes("standardBindings") && columnFromSecurityField(field) !== null),
				)
			: [];
		if (kept.length) result[id] = kept;
		else delete result[id];
	}
	return result;
}

export function effectiveValueSource(
	model: ImportModel,
	field: ImportField,
	context: ImportValueSourceContext,
): ImportValueSource {
	const custom = context.customFields?.[model.dbtUniqueId] || [];
	if (
		custom.includes(field) ||
		(field === "standardBindings" && custom.some((item) => columnFromSecurityField(item) !== null))
	)
		return "ITEM_OVERRIDE";
	const semantics = model.semantics;
	const keys = semantics?.groupKeys;
    if (field === "domainId") return context.keyMappings?.DOMAIN?.[semantics?.domainCode || ""]
        ? "KEY_MAPPING" : !semantics?.domainCode?.trim() && context.defaults.domainId ? "BATCH_DEFAULT" : "UNSET";
    if (field === "dimensionDefinitionId") return context.keyMappings?.DIMENSION_DEFINITION?.[semantics?.dimensionDefinitionCode || ""]
        ? "KEY_MAPPING" : semantics?.dimensionDefinitionCode ? "PACKAGE_META" : "UNSET";

	if (field === "businessProcessId")
		return context.keyMappings?.BUSINESS_PROCESS?.[keys?.businessProcessKey || ""]
			? "KEY_MAPPING"
			: context.defaults.businessProcessId
				? "BATCH_DEFAULT"
				: "UNSET";
	if (field === "dataMartId")
		return context.keyMappings?.DATA_MART?.[keys?.dataMartKey || ""]
			? "KEY_MAPPING"
			: context.defaults.dataMartId
				? "BATCH_DEFAULT"
				: "UNSET";
	if (field === "subjectDomainId")
		return context.keyMappings?.SUBJECT_DOMAIN?.[keys?.subjectDomainKey || ""]
			? "KEY_MAPPING"
			: context.defaults.subjectDomainId
				? "BATCH_DEFAULT"
				: "UNSET";
	if (field === "standardBindings") {
		const keyLevel = context.domainLevels?.[semantics?.domainCode || ""];
		const selected = keyLevel || context.defaults.securityLevel;
		const floor = importLevelFloor(model, context.classificationFloors);
		if ((classificationRank(floor) ?? -1) > (classificationRank(selected) ?? -1)) {
			if (floor !== packageClassificationFloor(model)) return "UPSTREAM_FLOOR";
			return semantics?.valueSource?.classificationFloor === "DIRECTORY_RULE" ? "DIRECTORY_RULE" : "PACKAGE_META";
		}
		return keyLevel ? "KEY_MAPPING" : selected ? "BATCH_DEFAULT" : "UNSET";
	}
	if (field === "businessName") return semantics?.displayName || model.name ? "PACKAGE_META" : "UNSET";
	if (field === "businessDefinition") return model.description ? "PACKAGE_META" : "UNSET";
	const sourceField = field === "businessKeys" ? "grain" : field;
	const value = semantics?.[sourceField as keyof NonNullable<ImportModel["semantics"]>];
	if (value === undefined || value === null || value === "") return "UNSET";
	return semantics?.valueSource?.[sourceField] === "DIRECTORY_RULE" ? "DIRECTORY_RULE" : "PACKAGE_META";
}

export function conventionRuleNumbers(model: ImportModel): string {
	const match = model.semantics?.overrideSource?.match(/dts_project\.yml#rules\[([\d, ]+)\]/);
	return match
		? match[1]
				.split(",")
				.map((value) => value.trim())
				.filter(Boolean)
				.join("、")
		: "";
}
