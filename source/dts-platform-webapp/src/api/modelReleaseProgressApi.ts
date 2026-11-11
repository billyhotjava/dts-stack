import api from "@/api/apiClient";
import type { ModelCurrentProgress } from "./modelCurrentProgress";
import type { MaterializationPlanStrategy } from "./modelMaterializationApi";
import type { ReleaseCandidateDeliveryStatus, StructureBuildResult } from "./modelSpecApi";

/** Whether the model's table exists. */
export type ReleaseProgressStructureState = "NONE" | "BUILDING" | "READY" | "FAILED";

/** Whether the model has been calculated with real data, and how far its release has come. */
export type ReleaseProgressDataState =
	| "NONE"
	| "QUEUED"
	| "WAITING_DATA"
	| "TRIAL_RUNNING"
	| "TRIAL_BUILT"
	| "TRIAL_FAILED"
	| "TRIAL_PASSED"
	| "REVIEWING"
	| "PUBLISHING"
	| "PUBLISHED"
	| "OUTDATED";

export type ReleaseProgressAction =
	| "NONE"
	| "BUILD"
	| "RETRY_BUILD"
	| "RUN_QUALITY"
	| "SUBMIT_REVIEW"
	| "APPROVE"
	| "PUBLISH"
	| "RETRY_PUBLICATION";

export type ReleaseProgressModel = {
	progress?: ModelCurrentProgress | null;
	modelSpecId: string;
	modelName: string;
	revision: number;
	structure: ReleaseProgressStructureState;
	data: ReleaseProgressDataState;
	/** ODS tables the model still waits for. */
	waitingFor: string[];
	candidateId: string | null;
	note: string | null;
};

export type ReleaseProgressCandidate = {
	id: string;
	version: number;
	origin: string | null;
	status: ReleaseCandidateDeliveryStatus;
	reviewRequired: boolean;
	modelSpecIds: string[];
	allowedActions: string[];
	primaryBlocker: { code: string; message: string } | null;
	/** Upstream models outside this release that are not published yet; publishing waits for them. */
	waitingUpstreams?: { modelSpecId: string; name: string }[];
};

/** The one action the page offers next; the server chooses it from the progress of every selected model. */
export type ReleaseProgressPrimary = {
	action: ReleaseProgressAction;
	label: string;
	hint: string | null;
	candidateId: string | null;
	candidateVersion: number | null;
};

export type ReleaseProgress = {
	environment: string;
	summary: string;
	primary: ReleaseProgressPrimary;
	models: ReleaseProgressModel[];
	candidates: ReleaseProgressCandidate[];
};

export type ReleaseProgressBuildResult = {
	started: boolean;
	structureBuild: StructureBuildResult | null;
	progress: ReleaseProgress;
};

const progressResource = (planId: string) =>
	`/modeling/plans/${encodeURIComponent(planId)}/release-candidates/progress`;

export const getReleaseProgress = (planId: string, data: { environment: string; modelSpecIds: string[] }) =>
	api.post<ReleaseProgress>({ url: progressResource(planId), data, _skipErrorToast: true } as any);

/**
 * The build button: the server closes releases that cannot go on, builds the missing tables and queues the trial
 * builds. Keep the key until the request succeeded, so a retry replays it instead of starting a second build.
 */
export const startReleaseProgressBuild = (
	planId: string,
	intentKey: string,
	data: { environment: string; modelSpecIds: string[]; strategy?: MaterializationPlanStrategy },
) =>
	api.post<ReleaseProgressBuildResult>({
		url: `${progressResource(planId)}/build`,
		headers: { "Idempotency-Key": intentKey },
		data,
		timeout: 120000,
		_skipErrorToast: true,
	} as any);

export type ReleaseProgressPublishResult = {
	/** Releases published by this request, upstream first. */
	published: { candidateId: string; modelNames: string[]; status: ReleaseCandidateDeliveryStatus }[];
	/** Why publishing stopped before every ready release was published; null when nothing stopped it. */
	failure: string | null;
	progress: ReleaseProgress;
};

/**
 * The publish button: the server publishes every ready release of the selection one after another, upstream first
 * (ODS → DWD → DWS → ADS), and stops at the first one that does not end published.
 */
export const publishReleaseProgress = (
	planId: string,
	intentKey: string,
	data: { environment: string; modelSpecIds: string[]; reason?: string },
) =>
	api.post<ReleaseProgressPublishResult>({
		url: `${progressResource(planId)}/publish`,
		headers: { "Idempotency-Key": intentKey },
		data,
		timeout: 600000,
		_skipErrorToast: true,
	} as any);
