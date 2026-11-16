import api from "./apiClient";

export type ExecutionFileSource = {
	fileId: string | null;
	fileHash: string | null;
	fileType: "excel" | "csv" | null;
	originalName: string | null;
	sheetName: string | null;
	sheetIndex: number | null;
	rowNumberKind: string;
	contractVersion: number;
	positionVerified: boolean;
	reason: string | null;
};

export const getExecutionFileSource = (taskId: number, executionId: number) =>
	api.get<ExecutionFileSource>({ url: `/ingestion/tasks/${taskId}/executions/${executionId}/file-source` });
