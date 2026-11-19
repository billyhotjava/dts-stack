import api from "@/api/apiClient";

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
	publicationKind: "LEGACY_RELEASE" | "DEFINITION_PUBLICATION" | "STRUCTURE_BUILD";
	publicationId: string;
};

export const getFixedTaskScope = (planId: string, bindingId: string) =>
	api.get<FixedTaskScopeEntry[]>({
		url: `/modeling/plans/${encodeURIComponent(planId)}/execution-bindings/${encodeURIComponent(bindingId)}/scope`,
		_skipErrorToast: true,
	} as any);
