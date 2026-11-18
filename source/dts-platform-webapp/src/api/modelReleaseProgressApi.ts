import api from "@/api/apiClient";
import type { ModelCurrentProgress } from "./modelCurrentProgress";
import type { MaterializationPlanStrategy } from "./modelMaterializationApi";
import type { StructureBuildResult } from "./modelSpecApi";

/** Whether the model's table exists. */
export type ReleaseProgressStructureState = "NONE" | "BUILDING" | "READY" | "FAILED";

/** Whether the model has been calculated with real data, and how far its release has come. */
export type ReleaseProgressDataState =
	| "NONE"
	| "QUEUED"
	| "RUNNING"
	| "SUCCEEDED"
	| "TRIAL_SUCCEEDED"
	| "FAILED"
	| "UNKNOWN";
export type ReleaseProgressAction = "NONE" | "BUILD";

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
 * The build button creates selected table structures. Data execution requires a separate run plan. Keep the key until the request succeeded, so a retry replays it instead of starting a second build.
 */
export const startReleaseProgressBuild = (
	planId: string,
	intentKey: string,
	data: {
		environment: string;
		modelSpecIds: string[];
		strategy?: MaterializationPlanStrategy;
		odsSelections?: import("./odsPreparationApi").OdsSelection[];
		reuseTargets?: { modelSpecId: string; baseline: string }[];
	},
) =>
	api.post<ReleaseProgressBuildResult>({
		url: `${progressResource(planId)}/build`,
		headers: { "Idempotency-Key": intentKey },
		data,
		timeout: 120000,
		_skipErrorToast: true,
	} as any);
