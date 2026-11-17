import type { ModelDraftOperationCommand } from "@/api/modelSpecApi";
import type { UpdateModelSpecCommand } from "@/features/modeling/contracts/modelSpecV2Contract";
import type { ModelSpecDraft, ModelSaveContext } from "./modelWorkbenchService";

export const createCommandForDraft = (
	draft: ModelSpecDraft,
	update: UpdateModelSpecCommand,
	_context: ModelSaveContext,
): ModelDraftOperationCommand["create"] => {
	const createBase = {
		planId: draft.planId,
		domainId: draft.domainId,
		name: draft.name.trim(),
		description: draft.description.trim() || null,
		warehouseLayerCode: update.warehouseLayerCode,
		businessProcessId: update.modelType === "FACT" ? update.businessProcessId : null,
		dataMartId: update.modelType === "APPLICATION" ? update.dataMartId : null,
		subjectDomainId: update.modelType === "APPLICATION" ? update.subjectDomainId : null,
		idempotencyKey: draft.creationOperationId || draft.implementationIdempotencyKey,
	};
	return { ...createBase, modelType: update.modelType };
};
