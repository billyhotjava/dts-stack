import api from "./apiClient";

export type FileScopePreview = {
	objectId: number | null;
	currentBatchId: string | null;
	currentRows: number;
	legacyRows: boolean;
	blockedReason: string | null;
	observedAt: string;
};

export const previewFileScope = (data: {
	taskId?: number;
	dataSourceId: string;
	targetTable: string;
	scopeCode: string;
	periodCode: string;
}) => api.post<FileScopePreview>({ url: "/ingestion/file-scope-preview", data });
