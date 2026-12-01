import api from "@/api/apiClient";

export type FixedTaskScopeEntry = {
	modelSpecId: string;
	modelName: string;
	view?: boolean;
	modelRevision: number;
	modelChecksum: string;
	implementationId: string | null;
	implementationRevision: number;
	implementationChecksum: string;
	dbtUniqueId: string | null;
	targetIdentifier: string;
	publicationKind: "LEGACY_RELEASE" | "DEFINITION_PUBLICATION" | "STRUCTURE_BUILD" | "VIEW";
	publicationId: string | null;
};

export const getFixedTaskScope = (planId: string, bindingId: string) =>
	api.get<FixedTaskScopeEntry[]>({
		url: `/modeling/plans/${encodeURIComponent(planId)}/execution-bindings/${encodeURIComponent(bindingId)}/scope`,
		_skipErrorToast: true,
	} as any);
