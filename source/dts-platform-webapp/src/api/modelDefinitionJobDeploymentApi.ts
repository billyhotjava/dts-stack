import api from "@/api/apiClient";
import type { PlanExecutionDeployment } from "./modelSpecApi";

export type DefinitionTaskInput = {
	publicationId: string;
	modelSpecId: string;
	modelRevision: number;
	modelChecksum: string;
	modelName: string;
	implementationId: string | null;
	implementationRevision: number | null;
	implementationChecksum: string | null;
	dbtUniqueId: string | null;
	targetIdentifier: string | null;
	materialization: string | null;
};
export type ReadyDefinitionTaskInput = DefinitionTaskInput & {
	implementationId: string;
	implementationRevision: number;
	implementationChecksum: string;
	dbtUniqueId: string;
	targetIdentifier: string;
	materialization: "table" | "view" | "incremental";
};
export type ReadyDefinitionTaskOption = { input: ReadyDefinitionTaskInput; canDeploy: true; blocker: null };
export type DefinitionTaskOption =
	| ReadyDefinitionTaskOption
	| {
			input: DefinitionTaskInput;
			canDeploy: false;
			blocker: string;
	  };
export type DefinitionTaskOptions = {
	planId: string;
	environment: string;
	observedAt: string;
	items: DefinitionTaskOption[];
	hasMore: boolean;
	nextCursor: string | null;
};
export type DefinitionTaskSelection = {
	publicationId: string;
	implementationRevision: number;
	implementationChecksum: string;
};
export type DefinitionTaskDeploymentRequest = {
	deploymentId: string;
	environment: string;
	selections: DefinitionTaskSelection[];
};
const resource = (planId: string) => `/modeling/plans/${encodeURIComponent(planId)}/execution-bindings`;

export const listDefinitionTaskOptions = (planId: string, environment: string, afterModelId?: string | null) =>
	api.get<DefinitionTaskOptions>({
		url: `${resource(planId)}/definition-publications`,
		params: { environment, afterModelId: afterModelId || undefined, pageSize: 100 },
		_skipErrorToast: true,
	} as any);
export const deployDefinitionTask = (planId: string, request: DefinitionTaskDeploymentRequest) =>
	api.post<PlanExecutionDeployment>({
		url: `${resource(planId)}/definition-deployments`,
		data: request,
		_skipErrorToast: true,
	} as any);

export type FixedTaskScopeEntry = {
    modelSpecId: string;
    modelName: string;
    modelRevision: number;
    modelChecksum: string;
    implementationId: string;
    implementationRevision: number;
    implementationChecksum: string;
    dbtUniqueId: string;
    targetIdentifier: string;
    publicationKind: "LEGACY_RELEASE" | "DEFINITION_PUBLICATION";
    publicationId: string;
};
export const getFixedTaskScope = (planId: string, bindingId: string) =>
    api.get<FixedTaskScopeEntry[]>({
        url: resource(planId) + "/" + encodeURIComponent(bindingId) + "/scope",
        _skipErrorToast: true,
    } as any);
