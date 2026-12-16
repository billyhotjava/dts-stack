import api from "@/api/apiClient";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";

export type CreateResModelCommand = {
	planId?: string;
	departmentCode?: string;
	domainId?: string;
	name: string;
	targetDataSourceId: string;
	targetTable: string;
	createTable: boolean;
};

export function createResModel(data: CreateResModelCommand) {
	const config = { url: "/modeling/res-models", data, _skipErrorToast: true };
	return api.post<ModelSpecView>(config);
}
