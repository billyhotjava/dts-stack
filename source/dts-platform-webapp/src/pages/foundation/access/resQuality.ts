import api from "@/api/apiClient";
import type { ResChannel, ResVariable } from "@/api/ingestion";

export type RevisionKey = { taskId: number; revisionId: string };
export type SourceKey = RevisionKey & { sourceLine: number; variable?: string };
export type SourceResult = SourceKey & {
	variable: string;
	unit: string;
	sourceColumn: number;
	raw: string;
	parsed: string;
	timeS: string;
	executionId: number;
};

type FindingKey = { ruleCode: string; variable: string; sourceLine: number };
export type Finding = FindingKey & { kind: "ALL_ZERO" | "CONSTANT"; severity: string };
export type Review = FindingKey & { decision: "ACKNOWLEDGED" | "INVESTIGATE"; comment: string };
export type ReviewRecord = Review & { reviewedBy: string; reviewedAt: string; id: number };
export type QualityReport = RevisionKey & {
	caseKey: string;
	fileName: string;
	fileSha256: string;
	templateVersion: string;
	dictionaryVersion: string;
	ruleVersion: string;
	qualityStatus: string;
	targetDataSourceId: string;
	targetTable: string;
	executionId?: number;
	batchId?: string;
	status: string;
	effective: boolean;
	rowCount: number;
	firstDataLine: number;
	startTime: number;
	endTime: number;
	channels: ResChannel[];
	notProvided: ResVariable[];
	checks: { ruleCode: string; severity: string }[];
	findings: Finding[];
	reviews: ReviewRecord[];
	checkedAt: string;
};

export function qualityError(error: unknown, fallback: string) {
	const status = (error as { response?: { status?: number } })?.response?.status;
	if (status === 401 || status === 403) return "无权查看该修订，请核对表资产读取权限和文件密级。";
	if (status === 404) return "未找到对应记录，请核对修订、数据行和变量。";
	if (status === 409) return "原文件摘要已变化或入库记录与原件不符，请重新核对。";
	return fallback;
}

const path = (revisionId: string) => `/ingestion/wind/revisions/${encodeURIComponent(revisionId)}`;
export async function lookupSource({ taskId, revisionId, sourceLine, variable = "Time" }: SourceKey) {
	const result = await api.get<SourceResult>({
		url: `${path(revisionId)}/source`,
		params: { taskId, sourceLine, variable },
	});
	if (
		result?.revisionId !== revisionId ||
		result.taskId !== taskId ||
		result.sourceLine !== sourceLine ||
		result.variable !== variable ||
		typeof result.raw !== "string" ||
		typeof result.parsed !== "string"
	)
		throw new Error("原始行与请求不匹配");
	return result;
}

export async function qualityReport({ taskId, revisionId }: RevisionKey) {
	const report = await api.get<QualityReport>({ url: `${path(revisionId)}/quality`, params: { taskId } });
	if (
		report?.revisionId !== revisionId ||
		report.taskId !== taskId ||
		!Array.isArray(report.channels) ||
		!Array.isArray(report.checks) ||
		!Array.isArray(report.notProvided) ||
		!Array.isArray(report.findings) ||
		!Array.isArray(report.reviews)
	)
		throw new Error("质量报告不可用");
	return report;
}

export async function reviewFinding({ taskId, revisionId }: RevisionKey, data: Review) {
	const response = await api.post<ReviewRecord>({ url: `${path(revisionId)}/reviews`, params: { taskId }, data });
	if (
		response?.variable !== data.variable ||
		response.sourceLine !== data.sourceLine ||
		response.ruleCode !== data.ruleCode ||
		!response.reviewedBy ||
		!response.reviewedAt
	)
		throw new Error("请刷新报告核对复核记录");
	return response;
}
