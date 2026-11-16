import api from "@/api/apiClient";
import type { ModelRunDateRange, ModelRunMode } from "./modelRunPlanApi";

type Binding = {
	id: string;
	version: number;
	jobRevision: number;
	environment: string;
	targetKey: string;
	status: string;
	desiredChecksum: string;
	deployedChecksum: string | null;
};
export type ModelVersionGraphOptions = {
	bindings: Binding[];
	moreBindings: boolean;
	recentRuns: { id: string; bindingVersion: number; status: string; observedAt: string }[];
};
export type ModelVersionGraphNode = {
	id: string;
	modelSpecId: string;
	modelRevision: number;
	modelChecksum: string | null;
	name: string;
	layer: string;
	implementationRevision: number | null;
	implementationChecksum: string | null;
	dbtUniqueId: string | null;
	targetIdentifier: string | null;
	status: string;
	referenceStatus: "KNOWN" | "UNKNOWN";
	invocationId: string | null;
	bundleChecksum: string | null;
	artifactMetadataVerified: boolean;
	observedAt: string;
};
export type ModelVersionGraph = {
	scope: "DEPLOYMENT" | "RUN";
	planId: string;
	binding: Binding;
	runGroupId: string | null;
	deploymentMatchesDesired: boolean;
	nodes: ModelVersionGraphNode[];
	edges: { source: string; target: string; kind: "FIXED_IMPLEMENTATION_INPUT" }[];
	incompleteReferences: boolean;
	columnLineageStatus: "UNCONFIRMED";
	stepObservationStatus: "NOT_COLLECTED";
	runMode: ModelRunMode | null;
	outputRange: ModelRunDateRange | null;
	runPlanChecksum: string | null;
	selectedBindingVersion: number;
	environment: string | null;
	executionTargetKey: string | null;
	observedAt: string;
};
const resource = (plan: string) => `/modeling/plans/${encodeURIComponent(plan)}/version-graphs`;
export const getModelVersionGraphOptions = (plan: string, bindingId?: string) =>
	api.get<ModelVersionGraphOptions>({
		url: `${resource(plan)}/options`,
		params: { bindingId },
		_skipErrorToast: true,
	} as Parameters<typeof api.get>[0]);
export const getModelVersionGraph = (plan: string, bindingId: string, runGroupId?: string) =>
	api.get<ModelVersionGraph>({
		url: resource(plan),
		params: { bindingId, runGroupId },
		_skipErrorToast: true,
	} as Parameters<typeof api.get>[0]);
