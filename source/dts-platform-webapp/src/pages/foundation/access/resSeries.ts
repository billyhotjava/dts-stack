import api from "@/api/apiClient";

export type ResChannel = {
	code: string;
	field: string;
	description: string;
	group: string;
	unit: string;
};
export type ResSeriesRequest = {
	targetDataSourceId: string;
	targetTable: string;
	taskIds: number[];
	revisionIds: string[];
	variables: string[];
	timeFrom: string;
	timeTo: string;
};
export type ResCursor = { revisionId: string; timeS: string };
export type ResDetail = ResCursor & { sourceLine: number; values: Record<string, number> };
export type ResPage = { rows: ResDetail[]; next?: ResCursor };
export type ResStats = {
	revisionId: string;
	caseKey: string;
	variable: string;
	unit: string;
	count: number;
	zeros: number;
	min: number | null;
	max: number | null;
	mean: number | null;
	first: number | null;
	last: number | null;
	peak?: { value: number; timeS: string; sourceLine: number } | null;
};
export type ResTrace = {
	revisionId: string;
	variable: string;
	unit: string;
	totalPoints: number;
	displayedPoints: number;
	downsampled: boolean;
	points: [string, number, number, boolean][];
	gaps: { left: string; right: string }[];
};
export type ResSeriesResult = ResPage & { stats: ResStats[]; series: ResTrace[] };
const url = "/wind/res/series/query";
const pageSize = 100;

export const resSeries = {
	async channels(request: ResSeriesRequest) {
		const response = await api.post<{ channels: ResChannel[] }>({ url, data: { ...request, mode: "OVERVIEW" } });
		if (!Array.isArray(response?.channels)) throw new Error("无法读取变量字典");
		return response.channels.filter((v) => v.field);
	},
	async query(request: ResSeriesRequest) {
		const data = await api.post<ResSeriesResult>({
			url,
			data: { ...request, mode: "SERIES", page: { size: pageSize }, maxDisplayPoints: 2000 },
		});
		if (!Array.isArray(data?.rows) || !Array.isArray(data.stats) || !Array.isArray(data.series))
			throw new Error("算例分析结果不完整");
		return data;
	},
	async page(request: ResSeriesRequest, after?: ResCursor) {
		const data = await api.post<ResPage>({ url, data: { ...request, mode: "PAGE", page: { size: pageSize, after } } });
		if (!Array.isArray(data?.rows)) throw new Error("未能取得明细");
		return data;
	},
	async export(request: ResSeriesRequest) {
		const file = await api.post<{ filename: string; csv: string; rowCount: number }>({
			url: "/wind/res/series/export",
			data: { ...request, mode: "SERIES" },
		});
		if (!file?.csv || !file.filename || !(file.rowCount > 0)) throw new Error("导出内容为空");
		return file;
	},
};
