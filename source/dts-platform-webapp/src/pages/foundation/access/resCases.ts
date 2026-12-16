import api from "@/api/apiClient";

// 历史算例只保存了专用表的绑定标识。新入库还需要建模方案和源模型标识。
export type ResProject = {
	projectId: string;
	name: string;
	table: string;
	modelId?: string;
	planId?: string;
	planName?: string;
};
export type BoundProject = ResProject & { sourceId: string };
export type CaseChoice = { caseKey: string; caseId?: string; expectedCurrentRevisionId?: string };
type Candidate = {
	caseId: string;
	caseKey: string;
	currentRevisionId?: string;
	version?: number;
	condition?: string;
	pending: boolean;
	taskId: number;
};
export type CaseResult = {
	suggestion: { caseKey: string; segments: string[]; match: "NEW" | "SAME_NAME" | "SAME_CONTENT"; taskId?: number };
	cases: Candidate[];
};
export type Revision = {
	revisionId: string;
	version: number;
	previousRevisionId?: string;
	status: string;
	fileName: string;
	condition?: string;
	rows?: number;
	taskId: number;
	executionId?: number;
	createdBy: string;
	createdAt: string;
};
const url = "/ingestion/wind/cases";
export const resCases = {
	async projects(targetDataSourceId: string, purpose: "read" | "import" = "read") {
		const data = await api.get<{ projects: ResProject[] }>({ url, params: { targetDataSourceId, purpose } });
		if (!Array.isArray(data?.projects)) throw new Error("目标数据模型列表不可用");
		return data.projects;
	},
	async lookup(targetDataSourceId: string, targetTable: string, fileName: string, fileSha256: string, caseKey: string) {
		const data = await api.get<CaseResult>({
			url,
			params: { targetDataSourceId, targetTable, fileName, fileSha256, caseKey, purpose: "import" },
		});
		if (!Array.isArray(data?.cases) || !["NEW", "SAME_NAME", "SAME_CONTENT"].includes(data?.suggestion?.match))
			throw new Error("算例核对结果不可用");
		return data;
	},
	async history(targetDataSourceId: string, targetTable: string, caseId: string) {
		const data = await api.get<{ versions: Revision[] }>({ url, params: { targetDataSourceId, targetTable, caseId } });
		if (!Array.isArray(data?.versions)) throw new Error("版本记录不可用");
		return data.versions;
	},
};
