import api from "@/api/apiClient";

export type ModelRevisionSummary = {
	revision: number;
	checksum: string;
	status: string;
	savedAt: string;
};

export type ModelRevisionHistoryPage = {
	currentRevision: number;
	content: ModelRevisionSummary[];
	nextBeforeRevision: number | null;
};

export const getModelRevisionHistory = (modelId: string, beforeRevision?: number | null) =>
	api.get<ModelRevisionHistoryPage>({
		url: `/modeling/model-specs/${encodeURIComponent(modelId)}/revisions`,
		params: { limit: 20, ...(beforeRevision == null ? {} : { beforeRevision }) },
		_skipErrorToast: true,
	} as Parameters<typeof api.get>[0]);
