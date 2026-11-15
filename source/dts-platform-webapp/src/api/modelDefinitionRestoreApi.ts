import api from "@/api/apiClient";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";

export type RestoreModelDefinitionCommand = {
	sourceChecksum: string;
	expectedRevision: number;
	expectedChecksum: string;
	comment: string;
};
export type ModelDefinitionRestoreProvenance = {
	modelSpecId: string;
	revision: number;
	checksum: string;
	sourceRevision: number;
	sourceChecksum: string;
	actorId: string;
	comment: string;
	createdAt: string;
};
export type ModelDefinitionRestoreResult = {
	modelSpec: ModelSpecView;
	restoredFrom: ModelDefinitionRestoreProvenance;
};
const revisionPath = (id: string, revision: number) =>
	`/modeling/model-specs/${encodeURIComponent(id)}/revisions/${encodeURIComponent(String(revision))}`;
export const restoreModelDefinition = (id: string, revision: number, data: RestoreModelDefinitionCommand) =>
	api.post<ModelDefinitionRestoreResult>({
		url: `${revisionPath(id, revision)}/restore`,
		data,
		_skipErrorToast: true,
	} as Parameters<typeof api.post>[0]);
export const getModelDefinitionRestoreSource = (id: string, revision: number) =>
	api.get<ModelDefinitionRestoreProvenance | null | undefined>({
		url: `${revisionPath(id, revision)}/restore-source`,
		_skipErrorToast: true,
	} as Parameters<typeof api.get>[0]);
