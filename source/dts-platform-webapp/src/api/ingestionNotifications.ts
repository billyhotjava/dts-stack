import api from "./apiClient";

export type IngestionNotificationOutcome = {
	status: string;
	attemptCount: number;
	maxAttempts: number;
	nextAttemptAt: string | null;
	error: string | null;
	workflowId: string | null;
	canRetry: boolean;
};

export type IngestionNotifications = {
	executionId: number;
	dataStatus: string;
	lineage: IngestionNotificationOutcome;
	quality: IngestionNotificationOutcome;
};

export const getIngestionNotifications = (taskId: number, executionId: number) =>
	api.get<IngestionNotifications>({ url: `/ingestion/tasks/${taskId}/executions/${executionId}/notifications` });

export const retryIngestionNotification = (taskId: number, executionId: number, kind: "lineage" | "quality") =>
	api.post<IngestionNotifications>({
		url: `/ingestion/tasks/${taskId}/executions/${executionId}/notifications/${kind}/retry`,
	});
