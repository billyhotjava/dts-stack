import api from "@/api/apiClient";

export type ModelOdsConsumer = {
	modelSpecId: string;
	revision: number;
	checksum: string;
	name: string;
	layer: string;
	logicalReference: boolean;
	implementationReference: boolean;
};
export type ModelOdsConsumption = {
	sourceModelSpecId: string;
	sourceRevision: number;
	sourceChecksum: string;
	scope: "VISIBLE_CURRENT_MODELS";
	content: ModelOdsConsumer[];
	inspectedVisibleModels: number;
	nextAfterModelId: string | null;
	observedAt: string;
};
export const getModelOdsConsumption = (
	model: string,
	params: { revision: number; checksum: string; afterModelId?: string },
) =>
	api.get<ModelOdsConsumption>({
		url: `/modeling/model-specs/${encodeURIComponent(model)}/consumers`,
		params: { ...params, limit: 100 },
		_skipErrorToast: true,
	} as Parameters<typeof api.get>[0]);
