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
