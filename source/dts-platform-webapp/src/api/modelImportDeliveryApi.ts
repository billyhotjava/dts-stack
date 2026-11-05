import api from "@/api/apiClient";
import type {
	MaterializationPlanPreview,
	MaterializationPlanStrategy,
	ReleaseCandidateCommandResult,
	ReleaseCandidateLifecycleAction,
} from "./modelSpecApi";

export type ImportDeliveryRow = {
	uniqueId: string;
	importStatus: string;
	action?: string;
	modelSpecId?: string;
	importedRevision?: number;
	currentRevision?: number;
	name?: string;
	layer?: string;
	domainId?: string;
	classification?: string;
	candidateId?: string;
	candidateVersion?: number;
	candidateStatus?: string;
	buildStatus?: string;
	buildMessage?: string;
	builtRevision?: number;
	publishedRevision?: number;
	publishedAt?: string;
	excluded: boolean;
};
export type ImportReviewRow = {
	modelSpecId: string;
	submittedRevision: number;
	currentRevision?: number;
	name: string;
	layer?: string;
	domainId?: string;
	classification?: string;
	changed: boolean;
};
export type ImportDeliveryCandidate = {
	id: string;
	version: number;
	status: string;
	environment: string;
	modelCount: number;
	reviewRequired: boolean;
	excludedModelIds: string[];
	allowedActions: ReleaseCandidateLifecycleAction[];
	review: ImportReviewRow[];
	submittedBy?: string;
	approvedBy?: string;
	qualityState?: string;
};
export type ImportDeliveryView = {
	runId: string;
	planId: string;
	rows: ImportDeliveryRow[];
	candidates: ImportDeliveryCandidate[];
	observedAt: string;
};
export type ImportDeliveryHistory = { runId: string; status: string; createdAt: string; modelCount: number };
const base = "/modeling/model-spec-imports";
export const getImportDelivery = (runId: string, environment: string) =>
	api.get<ImportDeliveryView>({
		url: `${base}/${encodeURIComponent(runId)}/delivery`,
		params: { environment },
		_skipErrorToast: true,
	} as any);
export const getImportDeliveryHistory = (planId: string) =>
	api.get<ImportDeliveryHistory[]>({
		url: `${base}/delivery-history`,
		params: { planId },
		_skipErrorToast: true,
	} as any);
export const startImportDeliveryBuild = (
	runId: string,
	modelSpecIds: string[],
	plan: MaterializationPlanPreview,
	idempotencyKey: string,
	reason: string,
) =>
	api.post<ReleaseCandidateCommandResult>({
		url: `${base}/${encodeURIComponent(runId)}/delivery/build`,
		data: {
			modelSpecIds,
			environment: plan.environment,
			planChecksum: plan.planChecksum,
			strategy: plan.strategy as MaterializationPlanStrategy,
			idempotencyKey,
			reason,
		},
		_skipErrorToast: true,
	} as any);
export const commandImportDelivery = (
	runId: string,
	candidate: ImportDeliveryCandidate,
	action: string,
	idempotencyKey: string,
	reason: string,
	excludedModelIds: string[] = [],
) =>
	api.post<ReleaseCandidateCommandResult>({
		url:
			base +
			"/" +
			encodeURIComponent(runId) +
			"/delivery/" +
			encodeURIComponent(candidate.id) +
			"/" +
			encodeURIComponent(action),
		data: { expectedVersion: candidate.version, idempotencyKey, reason, excludedModelIds },
		_skipErrorToast: true,
	} as any);
