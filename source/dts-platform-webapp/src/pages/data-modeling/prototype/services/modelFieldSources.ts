import api from "@/api/apiClient";
import type {
	ModelImplementationFieldMapping,
	ModelImplementationInputMode,
	PhysicalAssetImplementationInput,
	UpstreamModelRevisionInput,
} from "@/features/modeling/contracts/modelImplementationContract";
import type { ModelSpecField } from "@/features/modeling/contracts/modelSpecV2Contract";
import { modelInputIds } from "./modelInputIdentity";
import { relationshipIntentsFromSettings } from "./modelRelationshipIntents";
import { deduplicationFromSettings, draftProcessingSettings } from "./modelTransformationSettings";
import { activatePipeline, pipelineFromSettings } from "./modelTransformPipeline";
import type { ModelSpecDraft } from "./modelWorkbenchService";

export type DefinitionSourceInput = PhysicalAssetImplementationInput | UpstreamModelRevisionInput;

export type DefinitionInputs = {
	schemaVersion: 1 | 2;
	/** null retains a relationship-only draft before a processing source is chosen. */
	inputMode: ModelImplementationInputMode | null;
	inputs: DefinitionSourceInput[];
	fieldMappings: ModelImplementationFieldMapping[];
	processing?: Record<string, unknown>;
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
	const processing = draftProcessingSettings(draft);
	const hasTransforms = Object.keys(processing).some((key) => key !== "relationshipIntents");
	if (
		!draft.fieldMappings.length &&
		!draft.definitionInputsEtag &&
		!hasTransforms &&
		!draft.relationshipIntents?.length
	)
		return null;
	if (!draft.implementationInputMode || draft.implementationInputMode === "GENERATED") {
		if (!draft.fieldMappings.length && (!hasTransforms || draft.generationStrategyType === "PIPELINE_ORCHESTRATION"))
			return draft.relationshipIntents?.length
				? {
						schemaVersion: 2,
						inputMode: null,
						inputs: [],
						fieldMappings: [],
						processing: { relationshipIntents: draft.relationshipIntents },
					}
				: null;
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
	return {
		schemaVersion: 2,
		inputMode: draft.implementationInputMode,
		inputs,
		fieldMappings: draft.pipeline ? [] : draft.fieldMappings,
		processing,
	};
}
export function hydrateDefinitionInputs(draft: ModelSpecDraft, saved: SavedDefinitionInputs | null): ModelSpecDraft {
	if (!saved) return draft;
	if (!saved.value) return { ...draft, definitionInputsEtag: saved.etag };
	const value = saved.value;
	if (value.schemaVersion === 1 && draft.pipeline) return { ...draft, definitionInputsEtag: saved.etag };
	const processing = value.schemaVersion === 2 ? value.processing || {} : null;
	const pipeline = processing ? pipelineFromSettings(processing) : draft.pipeline;
	const processingDraft = pipeline
		? activatePipeline(draft, pipeline)
		: processing
			? {
					...draft,
					pipeline: null,
					casts: (processing.casts || {}) as ModelSpecDraft["casts"],
					filters: (processing.filters || []) as ModelSpecDraft["filters"],
					fieldExpressions: (processing.fieldExpressions || null) as ModelSpecDraft["fieldExpressions"],
					deduplicateBy: (processing.deduplicateBy || processing.dedupBy || []) as string[],
					deduplication: deduplicationFromSettings(processing),
					joins: (processing.joins || []) as ModelSpecDraft["joins"],
					groupBy: (processing.groupBy || []) as string[],
					aggregations: (processing.aggregations || []) as ModelSpecDraft["aggregations"],
				}
			: draft;
	return {
		...processingDraft,
		relationshipIntents:
			processing && "relationshipIntents" in processing
				? relationshipIntentsFromSettings(processing)
				: draft.relationshipIntents,
		definitionInputsEtag: saved.etag,
		implementationInputMode: value.inputMode || "",
		authoringImplementationInputs: value.inputs,
		fieldMappings: pipeline ? [] : value.fieldMappings,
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
