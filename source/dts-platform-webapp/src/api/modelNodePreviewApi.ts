import api from "@/api/apiClient";
import type { TransformPipeline } from "@/pages/data-modeling/prototype/services/modelTransformPipeline";
import type { ModelRunBudget, ModelRunInput, ModelRunPlan } from "./modelRunPlanApi";

export type ModelNodePreviewRequest = {
	modelRevision: number;
	modelChecksum: string;
	implementationRevision: number;
	implementationChecksum: string;
	pipeline: TransformPipeline;
	selectedStepId: string;
	sources: {
		sourceBindingId: string;
		resolvedVersion: string;
		ingestionTaskId: number;
		batchId: string;
		executionId: number;
		range: null;
	}[];
	budget: ModelRunBudget;
	sampleRowsPerInput: number;
	limit: number;
	environment: string;
};
export type ModelNodeSourceRow = {
	sourceBindingId: string;
	taskId: number;
	executionId: number;
	batchId: string;
	fileChecksum: string | null;
	sheetName: string | null;
	rowNumber: string | null;
};
export type ModelNodePreviewResult = {
	previewId: string;
	modelSpecId: string;
	modelRevision: number;
	implementationChecksum: string;
	graphChecksum: string;
	selectedStepId: string;
	status: "QUEUED" | "RUNNING" | "SUCCEEDED" | "FAILED" | "CANCEL_REQUESTED" | "CANCELLED" | "EXPIRED";
	errorCode?: string;
	expiresAt: string;
	sampledBeforeTransform: boolean;
	masked: boolean;
	columns: { name: string; dataType: string }[];
	rows: Record<string, string | null>[];
	sourceRows: ModelNodeSourceRow[][];
	diagnosisStatus: string;
	badRows: { stepId: string; field: string; code: string; sourceRows: ModelNodeSourceRow[] }[];
	upstreams: ModelRunPlan["upstreams"];
};
const resource = (model: string) => `/modeling/model-specs/${encodeURIComponent(model)}/implementation/pipeline`;
export type PreviewExecutionFile = {
	fileId: string | null;
	fileHash: string | null;
	fileType: "excel" | "csv" | null;
	sheetName: string | null;
	sheetIndex: number | null;
	contractVersion: number;
	positionVerified: boolean;
};
/** F2 owns the frozen execution/file reference; F3 never reconstructs it from the editable task. */
export const getModelPreviewExecutionFile = (taskId: number, executionId: number) =>
	api.get<PreviewExecutionFile>({
		url: `/ingestion/tasks/${taskId}/executions/${executionId}/file-source`,
		_skipErrorToast: true,
	} as any);
export const createModelNodePreview = (model: string, data: ModelNodePreviewRequest) =>
	api.post<ModelNodePreviewResult>({
		url: `${resource(model)}/previews`,
		data,
		_skipErrorToast: true,
	} as any);
export const getModelNodePreview = (model: string, id: string) =>
	api.get<ModelNodePreviewResult>({
		url: `${resource(model)}/previews/${encodeURIComponent(id)}`,
		_skipErrorToast: true,
	} as any);
export const cancelModelNodePreview = (model: string, id: string) =>
	api.post<ModelNodePreviewResult>({
		url: `${resource(model)}/previews/${encodeURIComponent(id)}/cancel`,
		_skipErrorToast: true,
	} as any);
export const getNodePreviewBatch = (model: string, source: string, task: number, environment: string) =>
	api.get<ModelRunInput>({
		url: `${resource(model)}/sources/${encodeURIComponent(source)}/committed-batch/${task}`,
		params: { environment },
		_skipErrorToast: true,
	} as any);
