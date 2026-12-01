import api from "@/api/apiClient";

export type ModelRunMode = "TRIAL" | "INITIALIZE" | "INCREMENTAL" | "BACKFILL";
export type ModelRunInputScope = "SINGLE_BATCH" | "TABLE_SNAPSHOT";
export type ModelRunDateRange = { field: string; fromInclusive: string; toExclusive: string };
export type ModelChangeIntent = {
	kind: "KEY_STABLE_UPSERTS" | "VALUE_CORRECTION" | "DELETE" | "KEY_OR_DATE_CHANGE" | "DIMENSION_CHANGE";
	affectedRanges: ModelRunDateRange[];
	affectedScopeConfirmed: boolean;
};
export type ModelRunBudget = {
	maxInputRows: number;
	maxOutputRowsPerModel: number;
	maxEstimatedCost: number;
	timeoutSeconds: number;
	threads: number;
};
export type ModelRunInput = {
	sourceBindingId: string;
	resolvedVersion: string;
	taskId: number;
	executionId: number;
	batchId: string;
	committedRows: number;
	schemaName: string;
	tableName: string;
	dataSourceId: string;
	committedAt: string;
	coverageStatus: "RANGE" | "AS_OF" | "UNSPECIFIED" | "UNKNOWN";
	objectId?: number | null;
	inputScope?: ModelRunInputScope;
	columnDigest?: string | null;
};
export type ModelRunOptions = {
	bindingVersion: number;
	sources: { sourceBindingId: string; resolvedVersion: string; reference: string; batches?: ModelRunInput[] }[];
	executorLimits: { timeoutSeconds: number; threads: number };
	models: { modelSpecId: string; name: string }[];
	taskModelCount?: number;
	inputViewIds?: string[];
	taskViews?: { modelSpecId: string; name: string }[];
	incrementalSupported?: boolean;
	incrementalDisabledReason?: string | null;
};
export type ModelRunSelection = { selectedModelSpecIds: string[]; includeDownstream: boolean };
export type ModelRunRequest = {
	bindingVersion: number;
	mode: ModelRunMode;
	sources: {
		sourceBindingId: string;
		resolvedVersion: string;
		ingestionTaskId: number;
		batchId: string;
		executionId: number;
		range: ModelRunDateRange | null;
		inputScope?: ModelRunInputScope;
		objectId?: number | null;
		columnDigest?: string | null;
	}[];
	outputRange: ModelRunDateRange | null;
	budget: ModelRunBudget;
	replacementReason?: string | null;
	completeRangeReplacementConfirmed?: boolean;
	changeIntent?: ModelChangeIntent | null;
	initializeFromSelectedBatches?: boolean;
} & Partial<ModelRunSelection>;
export type ModelRunPlan = {
	id: string;
	checksum: string;
	expiresAt: string;
	bindingVersion: number;
	request: ModelRunRequest;
	inputs: ModelRunInput[];
	upstreams: {
		pin: { modelSpecId: string; modelRevision: number; implementationRevision: number };
		dataRunGroupId: string;
		schemaName: string;
		identifier: string;
		estimatedRows: number;
		committedAt: string;
	}[];
	target: { database: string; schema: string };
	estimates: { kind: string; objectId: string; totalCost: number; outputRows: number }[];
};
const resource = (plan: string, binding: string) =>
	`/modeling/plans/${encodeURIComponent(plan)}/execution-bindings/${encodeURIComponent(binding)}`;
export const getModelRunOptions = (plan: string, binding: string, selection?: ModelRunSelection) =>
	api.get<ModelRunOptions>({
		url: `${resource(plan, binding)}/run-plan-options`,
		...(selection ? { params: selection, paramsSerializer: { indexes: null } } : {}),
		_skipErrorToast: true,
	} as any);

export type ModelRecomputePreviewRow = {
	modelSpecId: string;
	name: string;
	status: "RECOMPUTE_NEEDED" | "INPUTS_MATCH" | "NEEDS_EVIDENCE";
	readyForRun?: boolean;
	reason: string;
	lastSucceededAt: string | null;
};

export type ModelRecomputePreview = {
	bindingId: string;
	environment: string;
	executionTargetKey: string;
	models: ModelRecomputePreviewRow[];
	taskViews?: { modelSpecId: string; name: string; requiresDeployment?: boolean }[];
};

export const getModelRecomputePreview = (plan: string, binding: string) =>
	api.get<ModelRecomputePreview>({
		url: `${resource(plan, binding)}/recompute-preview`,
		_skipErrorToast: true,
	} as any);

export const getModelRunTableSnapshot = (
	plan: string,
	binding: string,
	source: string,
	selection?: ModelRunSelection,
) =>
	api.get<ModelRunInput>({
		url: `${resource(plan, binding)}/sources/${encodeURIComponent(source)}/table-snapshot`,
		...(selection ? { params: selection, paramsSerializer: { indexes: null } } : {}),
		_skipErrorToast: true,
	} as any);

export const createModelRunPlan = (plan: string, binding: string, key: string, data: ModelRunRequest) =>
	api.post<ModelRunPlan>({
		url: `${resource(plan, binding)}/run-plans`,
		data,
		headers: { "Idempotency-Key": key },
		_skipErrorToast: true,
	} as any);

export const cancelModelRun = (plan: string, binding: string, group: string) =>
	api.post<{
		cancelRequested: boolean;
		dispatchStatus: string;
	}>({ url: `${resource(plan, binding)}/runs/${encodeURIComponent(group)}/cancel`, _skipErrorToast: true } as any);

export const recoverModelRun = (plan: string, binding: string, group: string, requestId: string) =>
	api.post<{ cancelRequested: boolean; dispatchStatus: string }>({
		url: `${resource(plan, binding)}/runs/${encodeURIComponent(group)}/recover`,
		data: { requestId },
		_skipErrorToast: true,
	} as any);

export const saveModelRunPolicy = (plan: string, binding: string, runPlan: ModelRunPlan) =>
	api.post<void>({
		url: `${resource(plan, binding)}/run-policy`,
		data: { runPlanId: runPlan.id, checksum: runPlan.checksum },
		_skipErrorToast: true,
	} as any);
