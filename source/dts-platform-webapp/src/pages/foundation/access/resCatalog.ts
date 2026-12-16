import api from "@/api/apiClient";

export type ResCaseScreenSummary = {
	allZeroChannels: number;
	channels: Record<string, { unit: string; mean: number; absolutePeak: number } | undefined>;
};

export type ResCatalogItem = {
	caseKey: string;
	caseId: string;
	revisionId: string;
	taskId: number;
	version: number;
	condition: string;
	fileName: string;
	rows: number;
	startTime: string;
	endTime: string;
	annotations: Record<string, { component: string; discipline: string }>;
	segments: string[];
	templateVersion: string;
	dictionaryVersion: string;
	summary?: ResCaseScreenSummary | null;
};

export const resCatalog = {
	async list(targetDataSourceId: string, targetTable: string): Promise<ResCatalogItem[]> {
		const data = await api.get<{ items: ResCatalogItem[] }>({
			url: "/ingestion/wind/catalog",
			params: { targetDataSourceId, targetTable },
		});
		return data.items;
	},
};
