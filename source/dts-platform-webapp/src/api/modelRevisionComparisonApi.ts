import api from "@/api/apiClient";

export type DefinitionValue = string | number | boolean | null | DefinitionValue[] | { [key: string]: DefinitionValue };
export type ModelDefinitionChange = {
	path: string;
	section: "FIELDS" | "STANDARDS" | "REFERENCES" | "DESIGN";
	kind: "ADDED" | "REMOVED" | "MODIFIED";
	beforeValue: DefinitionValue;
	afterValue: DefinitionValue;
	attention: { scope: "STRUCTURE" | "SECURITY" | "REFERENCES" | "RULES"; code: string; message: string }[];
};
export type ModelRevisionComparison = {
	modelSpecId: string;
	scope: "DESIGN_DEFINITION";
	fromVersion: { revision: number; checksum: string };
	toVersion: { revision: number; checksum: string };
	differences: {
		totalChanges: number;
		totalAttentionChanges: number;
		structureReviewRequired: boolean;
		offset: number;
		limit: number;
		nextOffset: number | null;
		content: ModelDefinitionChange[];
	};
};

export const getModelRevisionComparison = (modelId: string, fromRevision: number, toRevision: number, offset = 0) =>
	api.get<ModelRevisionComparison>({
		url: `/modeling/model-specs/${encodeURIComponent(modelId)}/revision-comparison`,
		params: { fromRevision, toRevision, offset, limit: 20 },
		_skipErrorToast: true,
	} as Parameters<typeof api.get>[0]);
