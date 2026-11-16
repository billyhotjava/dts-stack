import type { ModelStructureChangePlan } from "@/api/modelStructureChangePlanApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";

export const model = {
	id: "10000000-0000-0000-0000-000000000001",
	planId: "20000000-0000-0000-0000-000000000001",
	revision: 2,
	checksum: "a".repeat(64),
	modelType: "SOURCE",
	layer: "ODS",
	status: "DRAFT",
	name: "付款来源",
	fields: [],
} as unknown as ModelSpecView;
export const binding = {
	id: "30000000-0000-0000-0000-000000000001",
	version: 7,
	jobRevision: 4,
	environment: "prod",
	targetKey: "warehouse",
	status: "ACTIVE",
	desiredChecksum: "a".repeat(64),
	deployedChecksum: "a".repeat(64),
};
export const runId = "40000000-0000-0000-0000-000000000001";
export const graph = {
	scope: "RUN",
	planId: model.planId,
	binding,
	runGroupId: runId,
	deploymentMatchesDesired: true,
	selectedBindingVersion: 3,
	environment: "test",
	executionTargetKey: "historical-target",
	runMode: "TRIAL",
	outputRange: null,
	runPlanChecksum: "a".repeat(64),
	observedAt: "2026-11-17T00:00:00Z",
	incompleteReferences: false,
	columnLineageStatus: "UNCONFIRMED",
	stepObservationStatus: "NOT_COLLECTED",
	edges: [],
	nodes: [
		{
			id: "model-r2",
			modelSpecId: model.id,
			modelRevision: 2,
			modelChecksum: model.checksum,
			name: "付款明细",
			layer: "DWD",
			implementationRevision: 4,
			implementationChecksum: "b".repeat(64),
			dbtUniqueId: "model.dts.payments",
			targetIdentifier: "payments",
			status: "SUCCEEDED",
			referenceStatus: "KNOWN",
			invocationId: runId,
			bundleChecksum: "c".repeat(64),
			artifactMetadataVerified: false,
			observedAt: "2026-11-17T00:00:00Z",
		},
	],
};
export const consumption = {
	sourceModelSpecId: model.id,
	sourceRevision: 2,
	sourceChecksum: model.checksum,
	scope: "VISIBLE_CURRENT_MODELS",
	content: [
		{
			modelSpecId: "50000000-0000-0000-0000-000000000001",
			revision: 3,
			checksum: "b".repeat(64),
			name: "付款明细",
			layer: "DWD",
			logicalReference: true,
			implementationReference: false,
		},
	],
	inspectedVisibleModels: 100,
	nextAfterModelId: "60000000-0000-0000-0000-000000000001",
	observedAt: "2026-11-17T00:00:00Z",
};
export const request = {
	environment: "prod",
	executionTargetKey: "warehouse",
	selections: [
		{
			publicationId: "70000000-0000-0000-0000-000000000001",
			implementationRevision: 3,
			implementationChecksum: "b".repeat(64),
		},
	],
};
export function structurePlan(): ModelStructureChangePlan {
	return {
		schemaVersion: 1,
		planId: model.planId,
		environment: "prod",
		executionTargetKey: "warehouse",
		checksum: "a".repeat(64),
		observedAt: new Date().toISOString(),
		expiresAt: new Date(Date.now() + 300000).toISOString(),
		metadataOnly: true,
		entries: [
			{
				publicationId: request.selections[0].publicationId,
				definition: { modelSpecId: model.id, revision: 2, checksum: model.checksum },
				implementationRevision: 3,
				implementationChecksum: "b".repeat(64),
				ddlOwner: "MODEL_DEPLOYED",
				target: {
					physicalTargetKey: "physical-key",
					assetType: "DATASET",
					assetKey: "asset-key",
					dataSourceId: model.id,
					databaseName: "warehouse",
					schemaName: "dwd",
					identifier: "payments",
					objectId: 42,
				},
				expectedFingerprint: "d".repeat(64),
				action: "REVIEW_OWNERSHIP",
				changes: [],
				reasons: [],
				migration: null,
				observedAt: new Date().toISOString(),
				sourceObservationId: "observation-1",
				ownershipConfirmationId: null,
				canConfirmOwnership: true,
				retainedJobs: [],
			},
		],
	};
}
