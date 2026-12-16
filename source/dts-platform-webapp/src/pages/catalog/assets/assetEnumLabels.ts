// 资产域枚举的唯一中文字典。界面不得直接显示枚举原值——
// 未收录时降级为"未知（原值）"，使漏译在界面上可见且可被测试断言。

const normalizeKey = (value?: string | null) =>
	String(value ?? "")
		.trim()
		.toUpperCase();

/**
 * 把枚举原值解析为中文标签。
 * @param dict 枚举字典
 * @param value 枚举原值，允许空
 * @param fallback 空值时的显示，默认"未设定"
 */
export function resolveEnumLabel(
	dict: Record<string, string>,
	value?: string | null,
	fallback = "未设定",
): string {
	const key = normalizeKey(value);
	if (!key) return fallback;
	return dict[key] ?? `未知（${key}）`;
}

/** 治理状态：后端散落于 service/catalog 的字符串常量，全集见 sprint-75 spec F5/2.1 */
export const GOVERNANCE_STATUS_DICT: Record<string, string> = {
	GOVERNED: "已治理",
	PENDING_CLAIM: "待认领",
	PENDING_CLASSIFICATION: "待定级",
	PENDING_DOMAIN: "待归域",
	PENDING_GOVERNANCE: "待治理",
	PENDING_APPROVAL: "待审批",
	PENDING_LINEAGE: "待补血缘",
	PENDING_REVIEW: "待复核",
	DISABLED: "已停用",
};

/** 生命周期：对应 Java 枚举 CatalogAssetLifecycleStatus */
export const LIFECYCLE_STATUS_DICT: Record<string, string> = {
	DISCOVERED: "已发现",
	PENDING_GOVERNANCE: "待治理",
	DRAFT_GOVERNANCE: "治理草稿",
	TESTING: "测试中",
	ACTIVE: "生效",
	DEPRECATED: "已弃用",
	ARCHIVED: "已归档",
	BLOCKED: "已阻断",
	PENDING_REVIEW: "待复核",
};

export const CLASSIFICATION_DICT: Record<string, string> = {
	PUBLIC: "公开",
	INTERNAL: "内部",
	SECRET: "秘密",
	CONFIDENTIAL: "机密",
};

export const MATCH_STATUS_DICT: Record<string, string> = {
	MATCHED: "已映射",
	UNMATCHED: "未匹配",
	MANUAL_REVIEW: "人工确认",
};

/** 资产类型：Hive / JDBC 是产品名与技术标准名，按项目语言规范保持原形 */
export const ASSET_TYPE_DICT: Record<string, string> = {
	HIVE: "Hive",
	JDBC: "JDBC",
	FILE: "文件",
};

/**
 * 资产合同 missingGovernanceFields 的字段键（CatalogAssetGovernanceInspector /
 * CatalogAssetContractMapper#inspect）。界面展示为待办动作而非字段键（S10DC-172）。
 * 键经 normalizeKey 大写化，因此 warehouseLayer 对应 WAREHOUSELAYER。
 */
export const GOVERNANCE_GAP_FIELD_DICT: Record<string, string> = {
	OWNER: "缺少归属部门或负责人",
	OWNERDEPT: "缺少归属部门或负责人",
	CLASSIFICATION: "资产访问策略尚未初始化",
	WAREHOUSELAYER: "缺少仓库分层",
	SOURCESYSTEM: "缺少来源系统",
	DOMAIN: "缺少业务归属数据域",
	DOMAINID: "缺少业务归属数据域",
	ASSET: "资产不存在或已删除",
	CONSUMABLE: "资产暂不满足引用条件",
};

/** 消费资格原因码：对应 CatalogAssetSemanticsContract#evaluateEligibility */
export const ELIGIBILITY_REASON_DICT: Record<string, string> = {
	RELATION_MISSING: "物理表缺失",
	DOMAIN_UNASSIGNED: "未归属业务数据域",
	GOVERNANCE_INCOMPLETE: "治理信息不完整",
	NOT_PUBLISHED: "尚未发布",
	PUBLICATION_WITHDRAWN: "发布已撤回",
	SERVING_HEALTH_UNKNOWN: "数据服务健康状态未知",
	RELATION_STALE: "数据已过期，等待刷新",
	RELATION_FAILED: "数据服务异常",
	ASSET_DEPRECATED: "资产已弃用",
	ASSET_RETIRED: "资产已退役",
	QUALITY_EVIDENCE_MISSING: "缺少质量校验结果",
	QUALITY_FAILED: "质量校验未通过",
	ACCESS_EVIDENCE_MISSING: "缺少访问授权结果",
	ACCESS_DENIED: "访问授权未通过",
};

/** 治理缺口字段键 → 中文待办；未收录时降级为"未知（原值）"。 */
export const governanceGapLabel = (field: unknown): string =>
	resolveEnumLabel(GOVERNANCE_GAP_FIELD_DICT, String(field ?? ""), "资产暂不满足引用条件");

/** 消费资格原因码 → 中文说明；未收录时降级为"未知（原值）"。 */
export const eligibilityReasonLabel = (code: unknown): string =>
	resolveEnumLabel(ELIGIBILITY_REASON_DICT, String(code ?? ""), "未说明原因");
