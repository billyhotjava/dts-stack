import type { DbtImplementationDraft } from "@/api/dbtImplementationDraftApi";
import type { ModelAuthoringContext } from "@/api/modelAuthoringApi";

type AuthoringDraftState = DbtImplementationDraft["state"];

export function hasStaleAuthoringImplementation(context: ModelAuthoringContext | null): boolean {
	const open = context?.openDraft;
	const implementation = context?.implementation;
	return Boolean(
		open &&
			implementation &&
			(open.state === "DRAFT" || open.state === "VALIDATED") &&
			open.baseImplementationRevision &&
			open.baseImplementationChecksum &&
			(open.baseImplementationRevision !== implementation.implementationRevision ||
				open.baseImplementationChecksum !== implementation.implementationChecksum),
	);
}

export const shouldPersistBeforeAuthoringValidation = (
	draftState: AuthoringDraftState | null | undefined,
	modelDirty: boolean,
	codeDirty: boolean,
): boolean => draftState !== "VALIDATED" || modelDirty || codeDirty;
