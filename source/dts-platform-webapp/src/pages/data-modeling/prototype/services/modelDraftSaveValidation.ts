import type { ModelImplementationCapabilities } from "@/features/modeling/contracts/modelImplementationContract";
import { validateModelSpecUpdate } from "@/features/modeling/contracts/modelSpecV2Contract";
import { modelDraftToUpdateCommand, validateModelDraftInput, type ModelSpecDraft } from "./modelWorkbenchService";

/** A missing business assignment is a later submission gate; malformed supplied values remain errors. */
export function validateModelDraftSaveInput(draft: ModelSpecDraft, capabilities?: ModelImplementationCapabilities) {
	const errors = validateModelDraftInput(draft, capabilities);
	if (!draft.domainId.trim()) delete errors.domainId;
	if (!draft.businessProcessId?.trim()) delete errors.businessProcessId;
	if (!draft.dataMartId?.trim()) delete errors.dataMartId;
	if (!draft.subjectDomainId?.trim()) delete errors.subjectDomainId;
	// Supplied references must still satisfy the canonical contract.
	for (const issue of validateModelSpecUpdate(modelDraftToUpdateCommand(draft))) {
		if (
			["domainId", "businessProcessId", "dataMartId", "subjectDomainId"].includes(issue.field) &&
			typeof draft[issue.field as "domainId"] === "string" &&
			draft[issue.field as "domainId"].trim()
		) {
			errors[issue.field as "domainId"] = "请选择有效的业务归属";
		}
	}
	return errors;
}
