import api from "@/api/apiClient";
import type {
	ModelImplementationFieldMapping,
	ModelImplementationInputMode,
	PhysicalAssetImplementationInput,
	UpstreamModelRevisionInput,
} from "@/features/modeling/contracts/modelImplementationContract";
import type { ModelSpecField } from "@/features/modeling/contracts/modelSpecV2Contract";
import { modelInputIds } from "./modelInputIdentity";
import type { ModelSpecDraft } from "./modelWorkbenchService";

export type DefinitionSourceInput = PhysicalAssetImplementationInput | UpstreamModelRevisionInput;

export type DefinitionInputs = {
	schemaVersion: 1;
	inputMode: ModelImplementationInputMode;
	inputs: DefinitionSourceInput[];
	fieldMappings: ModelImplementationFieldMapping[];
};
export type SavedDefinitionInputs = { value: DefinitionInputs | null; etag: string };
export type SourceFieldPreview = {
	name: string;
	rawType: string;
	modelType: string | null;
	nullable: boolean | null;
	comment: string | null;
	securityLevel: string | null;
	warnings: string[];
};
export type FieldSourcePreview = {
	version: string;
	inputMode: ModelImplementationInputMode | null;
	input: DefinitionSourceInput | null;
	canAssociate: boolean;
	reason: string | null;
	fields: SourceFieldPreview[];
};
export const previewFieldSource = (request: Record<string, unknown>) =>
	api.post<FieldSourcePreview>({
		url: "/modeling/model-specs/field-sources/preview",
		data: request,
		timeout: 3000,
		_skipErrorToast: true,
	} as any);
export const loadDefinitionInputs = (id: string) =>
	api.get<SavedDefinitionInputs | null>({
		url: `/modeling/model-specs/${encodeURIComponent(id)}/definition-inputs`,
		_skipErrorToast: true,
	} as any);

export function definitionInputsOf(draft: ModelSpecDraft): DefinitionInputs | null {
	if (!draft.fieldMappings.length && !draft.definitionInputsEtag) return null;
	if (!draft.implementationInputMode || draft.implementationInputMode === "GENERATED") {
		if (!draft.fieldMappings.length) return null;
		throw new Error("请先选择字段对应关系的来源方式");
	}
	const order = modelInputIds(draft);
	const inputs: DefinitionSourceInput[] =
		draft.implementationInputMode === "PHYSICAL_ASSET"
			? [...draft.sourceRefs]
					.sort((a, b) => order.indexOf(`source:${a.sourceBindingId}`) - order.indexOf(`source:${b.sourceBindingId}`))
					.map((ref) => ({ sourceBindingId: ref.sourceBindingId || "", resolvedVersion: ref.resolvedVersion || "" }))
			: [...draft.dependsOn]
					.sort((a, b) => order.indexOf(`model:${a.modelSpecId}`) - order.indexOf(`model:${b.modelSpecId}`))
					.map((ref) => {
						const pin = (draft.authoringImplementationInputs || draft.implementationBase?.inputs || []).find(
							(input) => "modelSpecId" in input && input.modelSpecId === ref.modelSpecId,
						);
						if (!pin || !("modelSpecId" in pin) || pin.revision !== ref.revision || !pin.checksum.trim())
							throw new Error("上游模型缺少匹配的固定修订，请重新选择来源");
						return { modelSpecId: pin.modelSpecId, revision: pin.revision, checksum: pin.checksum };
					});
	return { schemaVersion: 1, inputMode: draft.implementationInputMode, inputs, fieldMappings: draft.fieldMappings };
}
export function hydrateDefinitionInputs(draft: ModelSpecDraft, saved: SavedDefinitionInputs | null): ModelSpecDraft {
	if (!saved) return draft;
	if (!saved.value) return { ...draft, definitionInputsEtag: saved.etag };
	const value = saved.value;
	return {
		...draft,
		definitionInputsEtag: saved.etag,
		implementationInputMode: value.inputMode,
		authoringImplementationInputs: value.inputs,
		fieldMappings: value.fieldMappings,
		sourceRefs:
			value.inputMode === "PHYSICAL_ASSET"
				? value.inputs.map((input, index) => {
						if (!("sourceBindingId" in input)) throw new Error("已保存来源格式不正确");
						const previous = draft.sourceRefs.find((ref) => ref.sourceBindingId === input.sourceBindingId);
						return {
							kind: "TABLE",
							ref: input.sourceBindingId,
							layer: "ODS",
							role: index === 0 ? "PRIMARY" : "JOINED",
							alias: null,
							joinType: null,
							joinExpression: null,
							...previous,
							sourceBindingId: input.sourceBindingId,
							resolvedVersion: input.resolvedVersion,
							sortOrder: index,
						};
					})
				: draft.sourceRefs,
		dependsOn:
			value.inputMode === "UPSTREAM_MODEL"
				? value.inputs.map((input) => {
						if (!("modelSpecId" in input)) throw new Error("已保存上游来源格式不正确");
						return { modelSpecId: input.modelSpecId, revision: input.revision };
					})
				: draft.dependsOn,
	};
}
const securityRank = (value?: string | null) => ["PUBLIC", "INTERNAL", "SECRET", "CONFIDENTIAL"].indexOf(value || "");
export function mergeImportedFields(
	existing: ModelSpecField[],
	incoming: ModelSpecField[],
	conflict: "skip" | "update",
): ModelSpecField[] {
	if (incoming.length > 500) throw new Error("单次最多导入 500 个字段");
	const keys = incoming.map((field) => field.name.trim().toLowerCase());
	if (new Set(keys).size !== keys.length || keys.some((name) => !/^[a-z_][a-z0-9_]*$/.test(name)))
		throw new Error("字段名重复或格式不正确，请改名后重试");
	const result = existing
		.filter((field) => field.name.trim() || field.displayName?.trim())
		.map((field) => ({ ...field }));
	for (const field of incoming) {
		const index = result.findIndex((item) => item.name.toLowerCase() === field.name.toLowerCase());
		if (index < 0) result.push({ ...field });
		else if (conflict === "update") {
			const original = result[index];
			result[index] = {
				...original,
				displayName: field.displayName,
				dataType: field.dataType,
				nullable: field.nullable,
				securityLevel:
					securityRank(original.securityLevel) >= securityRank(field.securityLevel)
						? original.securityLevel
						: field.securityLevel,
			};
		}
	}
	return result;
}
export function removeFieldReferences(draft: ModelSpecDraft, name: string): ModelSpecDraft {
	const casts = { ...draft.casts };
	delete casts[name];
	return {
		...draft,
		fieldMappings: draft.fieldMappings.filter((mapping) => mapping.targetField !== name),
		casts,
		fieldExpressions: draft.fieldExpressions?.fields.some((binding) => binding.targetField !== name)
			? {
					...draft.fieldExpressions,
					fields: draft.fieldExpressions.fields.filter((binding) => binding.targetField !== name),
				}
			: null,
		filters: draft.filters.filter((filter) => filter.field !== name),
		groupBy: draft.groupBy.filter((field) => field !== name),
		deduplicateBy: draft.deduplicateBy.filter((field) => field !== name),
		aggregations: draft.aggregations.filter((item) => item.targetField !== name && item.sourceField !== name),
	};
}
