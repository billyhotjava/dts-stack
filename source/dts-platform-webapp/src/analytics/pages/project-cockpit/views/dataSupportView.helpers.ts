type CoverageRow = {
	label?: string;
	value?: string;
};

type ChecklistRow = {
	id?: string;
	status?: string;
	title?: string;
};

type DataSourceRow = {
	name?: string;
	description?: string;
};

type BatchSummary = {
	batchId?: string;
	status?: string;
	issueRows?: number;
};

type QualitySummary = {
	issueCount?: number;
	unmappedSubprojectCount?: number;
	unknownDelayReasonCount?: number;
};

const BATCH_STATUS_LABELS: Record<string, string> = {
	MODELED: "已构建",
	READY: "已构建",
	SUCCESS: "已完成",
	EMPTY: "无数据",
	DISABLED: "未配置",
	MODEL_NOT_INSTALLED: "待安装模型",
	SOURCE_BINDING_REQUIRED: "待关联来源",
	SOURCE_BINDING_MISMATCH: "来源配置不一致",
	AUTH_REQUIRED: "请先登录",
	PERMISSION_DENIED: "无查看权限",
	AUTHORIZATION_UNAVAILABLE: "权限核验暂不可用",
	RESTRICTED_SOURCE: "来源受限",
	SOURCE_NOT_RESOLVED: "待登记来源",
	SOURCE_CLASSIFICATION_MISSING: "待确认密级",
	QUERY_FAILED: "查询失败",
	"": "未提供",
};

export function buildDataSupportSnapshot(
	lastUpdatedAt: string,
	batch: BatchSummary | null | undefined,
	quality: QualitySummary | null | undefined,
	coverage: CoverageRow[],
	missingChecklist: ChecklistRow[],
	dataSources: DataSourceRow[],
) {
	return {
		lastUpdatedAt,
		batchId: batch?.batchId ?? "",
		batchStatus: batch?.status ?? "",
		batchStatusLabel: BATCH_STATUS_LABELS[batch?.status ?? ""] || "待确认",
		coverageCount: coverage.length,
		pendingChecklistCount: missingChecklist.filter((item) => String(item.status ?? "").includes("待")).length,
		latestSourceName: (dataSources.length > 0 ? dataSources[dataSources.length - 1]?.name : "") ?? "",
		issueCount: Number(quality?.issueCount ?? 0),
		unmappedSubprojectCount: Number(quality?.unmappedSubprojectCount ?? 0),
		unknownDelayReasonCount: Number(quality?.unknownDelayReasonCount ?? 0),
		issueRows: Number(batch?.issueRows ?? 0),
	};
}
