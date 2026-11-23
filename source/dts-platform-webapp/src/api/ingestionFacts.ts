import api from "./apiClient";

export type IngestionTargetFact = {
	ownership: "MODEL_DEPLOYED" | "SOURCE_MANAGED" | "UNAVAILABLE";
	basis: string;
	environment: string | null;
	dataSourceId: string | null;
	schemaName: string | null;
	tableName: string | null;
	modelSpecId: string | null;
	physicalVersion: string | null;
	objectId: number | null;
};
export type IngestionAttemptFact = {
	id: number;
	executionId: string | null;
	batchId: string | null;
	status: string;
	createdAt: string;
	startTime: string | null;
	endTime: string | null;
	rowsRead: number | null;
	rowsWritten: number | null;
	taskRevisionId: number | null;
	failureCategory: string | null;
};
export type IngestionFacts = {
	schemaVersion: number;
	taskId: number;
	taskStatus: string;
	observedAt: string;
	configuredTarget: IngestionTargetFact;
	latestAttempt: IngestionAttemptFact | null;
	apiWorker?: {
		scope: "LOCAL_PROCESS";
		executionId: number | null;
		phase: "UNKNOWN" | "STARTING" | "RUNNING" | "STOP_REQUESTED" | "COMMITTING" | "FINISHING";
		observedAt: string;
	};
	lastCommittedBatch: {
		execution: IngestionAttemptFact;
		referenceStatus: "KNOWN" | "INCOMPLETE" | "UNAVAILABLE";
		coverageStatus: "UNSPECIFIED";
		target: IngestionTargetFact;
		targetTables: Array<{ name: string | null; qualifiedName: string | null }>;
		qualityWorkflowStatus: string | null;
		qualityWorkflowId: string | null;
	} | null;
};

export const getIngestionFacts = (taskId: number, environment?: string, options?: { suppressErrorToast?: boolean }) =>
	api.get<IngestionFacts>({
		url: `/ingestion/tasks/${taskId}/facts`,
		params: environment ? { environment } : undefined,
		...(options?.suppressErrorToast ? { _skipErrorToast: true } : {}),
	});
