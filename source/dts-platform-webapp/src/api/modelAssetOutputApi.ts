import api from "@/api/apiClient";

export type ModelAssetOutput = {
	modelSpecId: string;
	modelRevision: number;
	modelChecksum: string;
	modelName: string;
	sourceModel: boolean;
	environment: string;
	state: "UNVERIFIED" | "IDENTITY_UNAVAILABLE" | "UNREGISTERED" | "REGISTERED";
	relation: string | null;
	datasetId: string | null;
	task: {
		id: string;
		buildVersion: number;
		state: "PENDING" | "FAILED" | "SUCCEEDED";
		attempts: number;
		errorCode: string | null;
		errorMessage: string | null;
		canRetry: boolean;
	} | null;
	registration: {
		candidateId: string;
		candidateVersion: number;
		observationId: string;
		modelRevision: number;
		modelChecksum: string;
	} | null;
};

export const getModelAssetOutput = (id: string, environment: string, candidateId?: string) =>
	api.get<ModelAssetOutput>({
		url: `/modeling/model-specs/${encodeURIComponent(id)}/data-registration`,
		params: { view: "current", environment, candidateId },
		_skipErrorToast: true,
	} as any);

export type ModelRegistrationTask = {
	id: string; candidateId: string; buildVersion: number; environment: string; models: string[];
	state: string; attempts: number; errorMessage: string | null; updatedAt: string; canRetry: boolean;
	registrationPhase: "PHYSICAL_DISCOVERY" | "PUBLICATION"; errorCode: string | null;
};
export const listModelRegistrationTasks = (offset = 0) => api.get<{ items: ModelRegistrationTask[]; nextOffset: number | null }>({
	url: "/modeling/model-specs/registration-tasks", params: { offset }, _skipErrorToast: true,
} as any);
export const retryModelRegistrationTask = (task: Pick<ModelRegistrationTask, "id" | "buildVersion">) => api.post<void>({
	url: `/modeling/model-specs/registration-tasks/${encodeURIComponent(task.id)}/retry`,
	data: { buildVersion: task.buildVersion }, _skipErrorToast: true,
} as any);
export const registerModelData = (id: string, command: NonNullable<ModelAssetOutput["registration"]>) => api.post<string[]>({
	url: `/modeling/model-specs/${encodeURIComponent(id)}/data-registration`, data: command, _skipErrorToast: true,
} as any);
