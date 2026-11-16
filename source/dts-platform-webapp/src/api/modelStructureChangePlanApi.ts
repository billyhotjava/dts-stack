import api from "@/api/apiClient";
import type { ModelStructureFact } from "./modelModuleFactsApi";

export type ModelStructurePlanRequest = {
	environment: string;
	executionTargetKey: string;
	selections: { publicationId: string; implementationRevision: number; implementationChecksum: string }[];
};
export type ModelRetainedJob = {
	modelSpecId: string;
	bindingId: string;
	bindingVersion: number;
	jobRevision: number;
	scopeChecksum: string | null;
	deploymentChecksum: string | null;
	deployedChecksum: string | null;
	deploymentStatus: string;
	paused: boolean | null;
};
export type ModelStructureChangePlan = {
	schemaVersion: 1;
	planId: string;
	environment: string;
	executionTargetKey: string;
	checksum: string;
	observedAt: string;
	expiresAt: string;
	metadataOnly: true;
	entries: {
		publicationId: string;
		definition: { modelSpecId: string; revision: number; checksum: string };
		implementationRevision: number;
		implementationChecksum: string;
		ddlOwner: "MODEL_DEPLOYED";
		target: NonNullable<ModelStructureFact["physicalTarget"]>;
		expectedFingerprint: string;
		action: "CREATE" | "ALIGNED" | "REVIEW_OWNERSHIP" | "SHADOW_MIGRATION_REQUIRED";
		changes: { kind: string; field: string; beforeType: string | null; afterType: string | null }[];
		reasons: string[];
		migration: {
			originalTarget: NonNullable<ModelStructureFact["physicalTarget"]>;
			proposedShadowIdentifier: string;
			phases: string[];
			requiredInputs: string[];
			rollbackBoundary: string;
			retainedJobs: ModelRetainedJob[];
		} | null;
		observedAt: string;
		sourceObservationId: string | null;
		ownershipConfirmationId: string | null;
		canConfirmOwnership: boolean;
		retainedJobs: ModelRetainedJob[];
	}[];
};
export const previewModelStructureChanges = (plan: string, data: ModelStructurePlanRequest) =>
	api.post<ModelStructureChangePlan>({
		url: `/modeling/plans/${encodeURIComponent(plan)}/structure-change-plans`,
		data,
		_skipErrorToast: true,
	} as Parameters<typeof api.post>[0]);

export const confirmModelStructureOwnership = (
	plan: string,
	data: {
		modelSpecId: string;
		preview: ModelStructurePlanRequest;
		expectedPlanChecksum: string;
		idempotencyKey: string;
		comment: string;
		ownershipConfirmed: true;
	},
) =>
	api.post<{ confirmationId: string; modelSpecId: string; replayed: boolean }>({
		url: `/modeling/plans/${encodeURIComponent(plan)}/structure-ownership-confirmations`,
		data,
		_skipErrorToast: true,
	} as Parameters<typeof api.post>[0]);
