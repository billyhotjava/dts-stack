import { validateModelDraftSaveInput } from "./modelDraftSaveValidation";
import { definitionInputsOf, type SavedDefinitionInputs } from "./modelFieldSources";
import api from "@/api/apiClient";
import { saveModelDraftOperation } from "@/api/modelSpecApi";
import type { CanonicalModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { toModelSpecEtag, validateModelSpecUpdate } from "@/features/modeling/contracts/modelSpecV2Contract";
import { createCommandForDraft } from "./modelDraftCreateCommand";
import {
	type ModelDraftSaveResult,
	type ModelSaveContext,
	type ModelSpecDraft,
	modelDraftToUpdateCommand,
	prepareModelDraftForSave,
} from "./modelWorkbenchService";

export function validateModelDefinitionInput(draft: ModelSpecDraft) {
	const errors = validateModelDraftSaveInput({
		...draft,
		implementationInputMode: "",
		loadStrategy: "FULL",
		materialization: "table",
	});
	delete errors.implementationInputMode;
	delete errors.physicalName;
	delete errors.partitionFields;
	delete errors.transformations;
	if (!draft.name.trim()) errors.name = "请填写模型名称";
	return errors;
}

export async function saveModelDefinitionDraft(
	draft: ModelSpecDraft,
	context: ModelSaveContext,
): Promise<ModelDraftSaveResult> {
	if (draft.base) throw new Error("首次保存设计仅适用于新建模型");
	const prepared = prepareModelDraftForSave(draft, context.dimensionDefinitions);
	const errors = Object.values(validateModelDefinitionInput(prepared));
	if (errors.length) throw new Error(errors.join("；"));
	const writable = prepared;
	const modelSpec = modelDraftToUpdateCommand(writable);
	const issues = validateModelSpecUpdate(modelSpec).filter(
		(issue) =>
			issue.code !== "MODEL_SPEC_UPSTREAM_REQUIRED" && !(issue.code === "MODEL_SPEC_PLAN_REQUIRED" && !prepared.planId),
	);
	if (issues.length)
		throw new Error(issues.map((issue) => `${issue.field}：${issue.message || issue.code}`).join("；"));
	const saved = await saveModelDraftOperation({
		create: createCommandForDraft(writable, modelSpec, context),
		modelSpec,
		implementation: null,
		saveMode: "DEFINITION_ONLY",
		definitionInputs: definitionInputsOf(writable),
	});
	return { model: saved.model, implementation: saved.implementation, definitionInputs: saved.definitionInputs };
}

export async function saveExistingModelDefinition(
	draft: ModelSpecDraft,
	context: ModelSaveContext,
): Promise<ModelDraftSaveResult> {
	if (!draft.base || draft.base.compatibilityMode !== "CANONICAL") throw new Error("请先打开可编辑的模型草稿");
	const prepared = prepareModelDraftForSave(draft, context.dimensionDefinitions);
	const errors = Object.values(validateModelDefinitionInput(prepared));
	if (errors.length) throw new Error(errors.join("；"));
	const inputs = definitionInputsOf(prepared);
	const saved = await api.put<{ model: CanonicalModelSpecView; definitionInputs: SavedDefinitionInputs | null }>({
		url: `/modeling/model-specs/${encodeURIComponent(draft.base.id)}/definition-inputs`,
		headers: { "If-Match": toModelSpecEtag(draft.base) },
		data: {
			definition: modelDraftToUpdateCommand(prepared),
			inputs,
			expectedInputsEtag: prepared.definitionInputsEtag || null,
		},
		_skipErrorToast: true,
	} as any);
	return { model: saved.model, implementation: draft.implementationBase, definitionInputs: saved.definitionInputs };
}
