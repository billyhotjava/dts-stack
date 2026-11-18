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
