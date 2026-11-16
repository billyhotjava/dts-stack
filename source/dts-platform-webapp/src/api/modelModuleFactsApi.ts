import api from "@/api/apiClient";
import type { ModelRunDateRange } from "./modelRunPlanApi";

export type ModelFactScope = { environment: string; executionTargetKey: string };
export type ModelFact<T> = {
	referenceStatus: "KNOWN" | "UNKNOWN" | "UNAVAILABLE";
	value: T | null;
	reasonCode: string | null;
	observedAt: string;
};
type ModelRef = { modelSpecId: string; revision: number; checksum: string };
type ImplementationRef = { id: string | null; revision: number; checksum: string; ownership: string | null };
export type ModelStructureFact = {
	observationId: string;
	ownershipConfirmationId: string | null;
	deploymentId: string | null;
	pipelineRunGroupId: string;
	model: ModelRef;
	implementation: ImplementationRef;
	physicalTarget: {
		physicalTargetKey: string;
		assetType: "DATASET";
		assetKey: string;
		dataSourceId: string;
		databaseName: string;
		schemaName: string;
		identifier: string;
		objectId: number | null;
	} | null;
	relationType: string | null;
	relationExists: boolean;
	verified: boolean;
	matchesRequestedDefinition: boolean;
	columnsChecksum: string | null;
	errorCode: string | null;
	observedAt: string;
};
export type ModelJobFact = {
	bindingId: string;
	bindingVersion: number;
	jobRevision: number;
	model: ModelRef | null;
	implementation: ImplementationRef | null;
	deploymentStatus: string;
	desiredChecksum: string;
	deployedChecksum: string | null;
	paused: boolean | null;
	referenceStatus: "KNOWN" | "UNKNOWN";
	reasonCode: string | null;
	observedAt: string;
};
export type ModelRunFact = {
	pipelineRunId: string;
	pipelineRunGroupId: string;
	bindingId: string;
	bindingVersion: number;
	model: ModelRef;
	implementation: ImplementationRef;
	invocationId: string | null;
	runPlanId: string | null;
	runPlanChecksum: string | null;
	status: string;
	mode: string | null;
	outputRange: ModelRunDateRange | null;
	requestedRangeRelation: "EXACT" | "OVERLAP" | "DISJOINT" | "UNKNOWN";
	coverageCompleteness: "UNKNOWN";
	completeRangeReplacementConfirmed: boolean;
	errorCode: string | null;
	createdAt: string;
	observedAt: string;
};
export type ModelModuleFacts = {
	schemaVersion: 1;
	owner: "MODELING";
	scope: ModelFactScope & { model: ModelRef; requestedRange: ModelRunDateRange | null };
	definition: ModelFact<{ publicationId: string; withdrawn: boolean; publishedAt: string; withdrawnAt: string | null }>;
	implementation: ModelFact<{ reference: ImplementationRef; materialization: string; savedAt: string }>;
	structure: ModelFact<ModelStructureFact>;
	jobs: ModelFact<{ content: ModelJobFact[]; nextBeforeBindingId: string | null }>;
	lastCommittedRun: ModelFact<ModelRunFact>;
	runs: ModelFact<{ content: ModelRunFact[]; nextBeforeRunId: string | null }>;
	observedAt: string;
};
const resource = (modelId: string) => `/modeling/model-specs/${encodeURIComponent(modelId)}/facts`;
export const getModelFactScopes = (modelId: string) =>
	api.get<ModelFactScope[]>({ url: `${resource(modelId)}/scopes`, _skipErrorToast: true } as Parameters<
		typeof api.get
	>[0]);
export const getModelModuleFacts = (
	modelId: string,
	params: ModelFactScope & {
		revision: number;
		checksum: string;
		beforeRunId?: string;
		beforeBindingId?: string;
		rangeField?: string;
		fromInclusive?: string;
		toExclusive?: string;
		limit?: number;
	},
) =>
	api.get<ModelModuleFacts>({ url: resource(modelId), params, _skipErrorToast: true } as Parameters<typeof api.get>[0]);
