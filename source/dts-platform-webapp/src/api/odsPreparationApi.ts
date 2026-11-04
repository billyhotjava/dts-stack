import api from "@/api/apiClient";

export type OdsColumn = {
	name: string;
	dataType: string;
	nullable: boolean;
	primaryKey: boolean;
	generation: string;
	defaultValue?: string | null;
};
export type OdsPreparation = {
	modelSpecId: string;
	modelName: string;
	dataSourceId: string;
	executionTargetKey: string;
	databaseName: string;
	schemaName: string;
	tableName: string;
	objectId?: number | null;
	fingerprint: string;
	definitionChecksum: string;
	managed: boolean;
	physicalVersion?: string | null;
	dataState: string;
	action: "CREATE" | "REUSE" | "MIGRATE" | "BLOCKED";
	declaredColumns: OdsColumn[];
	actualColumns: OdsColumn[];
	changes: { kind: string; field: string; beforeType?: string | null; afterType?: string | null }[];
	blockers: string[];
	/** Plain text for each blocker, same order, from the backend. */
	reasons?: string[];
	inspectedAt: string;
};
const resource = (id: string) => `/modeling/model-specs/${encodeURIComponent(id)}/ods-preparation`;
export const adoptOdsTarget = (id: string, fingerprint: string, targetRelation: string) =>
	api.post<OdsPreparation>({
		url: `${resource(id)}/adopt`,
		data: { fingerprint, targetRelation },
		_skipErrorToast: true,
	} as any);
export const confirmOdsData = (id: string, fingerprint: string) =>
	api.post<OdsPreparation>({
		url: `${resource(id)}/confirm-data`,
		data: { fingerprint },
		_skipErrorToast: true,
	} as any);
