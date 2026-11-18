import api from "@/api/apiClient";

export type OdsColumn = {
	name: string;
	dataType: string;
	nullable: boolean;
	primaryKey: boolean;
	generation: string;
	defaultValue?: string | null;
};
export type OdsTableDecision = "CREATE" | "OBSERVE" | "ADOPT" | "MIGRATE" | "REPLACE";
export type OdsSelection = { modelSpecId: string; baseline: string; decision: OdsTableDecision | null };
export type OdsBuildReview = {
	baseline: string;
	maintainer: "MODEL_DEPLOYED" | "SOURCE_MANAGED" | "NONE";
	maintainerName?: string | null;
	explicitChoiceRequired?: boolean;
	departments: Record<string, number>;
	options: OdsTableDecision[];
	defaultDecision?: OdsTableDecision | null;
	estimatedRows?: number | null;
	bytes?: number | null;
	localWriters?: { name: string; columns: string[]; missingRequired: string[] }[];
	localModels?: string[];
	replacementChanges: { kind: string; field: string; beforeType?: string; afterType?: string }[];
};
export type OdsPreparation = {
	review?: OdsBuildReview;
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
export const inspectOdsTarget = (id: string) =>
	api.get<OdsPreparation>({ url: resource(id), _skipErrorToast: true } as any);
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
