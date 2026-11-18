import api from "@/api/apiClient";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
export type ModelIngestionTarget = {
	schemaVersion: 1;
 objectId?:number|null;physicalVersion?:string|null;
	modelSpecId: string; modelRevision: number; modelChecksum: string;
	implementationRevision: number; implementationChecksum: string;
	environment: string; candidateId: string; runGroupId: string; dataSourceId: string;
	databaseName: string; schemaName: string; tableName: string;
	columns: Array<{ name: string; dataType: string; nullable: boolean; primaryKey: boolean }>;
};
export const getModelIngestionTarget = (id: string, environment: string) => api.get<ModelIngestionTarget>({
	url: `/modeling/model-specs/${encodeURIComponent(id)}/ingestion-target`, params: { environment }, _skipErrorToast: true,
} as any);
/**
 * S10DC-237: source models the current user may bind to an ingestion task (own department, or all for
 * institute-level roles). Archived ones are included so a saved binding can still be named.
 */
export const listModelIngestionCandidates = () => api.get<ModelSpecView[]>({
	url: "/modeling/model-specs/ingestion-target-candidates", _skipErrorToast: true,
} as any);

/** F15 K3: the registration task created when a build is confirmed. */
export type ModelDataRegistrationStatus = {
	state: "UNTRACKED" | "MISSING" | "PENDING" | "SUCCEEDED" | "FAILED";
	errorCode: string | null;
	errorMessage: string | null;
	attempts: number;
};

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
export const getModelDataRegistrationStatus = (id: string, candidateId: string) =>
	api.get<ModelDataRegistrationStatus>({
		url: `/modeling/model-specs/${encodeURIComponent(id)}/data-registration`,
		params: { candidateId },
		_skipErrorToast: true,
	} as any);
export const registerModelData = (id: string, command: { candidateId: string; candidateVersion: number; modelRevision: number; modelChecksum: string }) => api.post<string[]>({
	url: `/modeling/model-specs/${encodeURIComponent(id)}/data-registration`, data: command, _skipErrorToast: true,
} as any);
