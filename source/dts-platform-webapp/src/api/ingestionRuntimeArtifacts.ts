import api from "./apiClient";

export type RuntimeArtifactPreview = {
	executionId: number;
	manifestChecksum: string | null;
	eligible: boolean;
	reason: string | null;
	retainUntil: string | null;
	cleanedAt: string | null;
	files: { kind: "job" | "dag"; name: string; bytes: number; sha256: string; present: boolean }[];
};

const path = (taskId: number, executionId: number) =>
	`/ingestion/tasks/${taskId}/executions/${executionId}/runtime-artifacts`;

export const previewRuntimeArtifacts = (taskId: number, executionId: number) =>
	api.get<RuntimeArtifactPreview>({ url: path(taskId, executionId) });

export const cleanupRuntimeArtifacts = (taskId: number, executionId: number, manifestChecksum: string) =>
	api.post<RuntimeArtifactPreview>({ url: `${path(taskId, executionId)}/cleanup`, data: { manifestChecksum } });
