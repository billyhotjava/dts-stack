export type ModelingWorkbenchView = "visual" | "code";
export type ModelingModeAccess = "EDIT" | "PREVIEW" | "BLOCKED";

const CAPABILITY_REASON_TEXT: Record<string, string> = {
	MODEL_AUTHORING_PROJECTION_NOT_PREPARED: "加工配置尚未生成，可继续编辑业务定义或进入代码视图。",
	MODEL_AUTHORING_PROJECTION_PENDING: "加工配置正在等待首次保存。",
	MODEL_AUTHORING_SOURCE_BUNDLE_UNAVAILABLE: "当前尚无可读取的代码文件。",
	MODEL_AUTHORING_PROJECTION_ALIAS_UNAVAILABLE: "SQL 查询缺少可识别的输出列别名，保留原始 SQL 代码维护",
	MODEL_AUTHORING_PROJECTION_WILDCARD_UNSAFE: "SQL 顶层包含星号通配符（SELECT *），无法静态推导字段映射",
	MODEL_AUTHORING_PROJECTION_SCHEMA_INCOMPLETE: "SQL 解析输出列尚未完整覆盖模型已声明字段",
	MODEL_AUTHORING_PROJECTION_MODEL_UNAVAILABLE: "代码包中未找到可映射的 dbt 模型节点",
	MODEL_AUTHORING_PROJECTION_UNAVAILABLE: "当前 SQL 结构暂不支持转换为可视化配置，保留在代码模式维护",
	MODEL_AUTHORING_READONLY: "当前模型处于只读状态",
	MODEL_AUTHORING_STATUS_READONLY: "当前模型状态仅支持只读查看",
	MODEL_AUTHORING_PUBLISHED_FORK_REQUIRED: "已发布版本不可直接修改，请先创建新草稿版本",
	MODEL_AUTHORING_VISUAL_REFERENCE_READ_ONLY: "代码已修改，可视化配置仅作只读参考",
	MODEL_REPRESENTATION_NO_IMPLEMENTATION: "尚未生成可读取的模型代码。",
	MODEL_REPRESENTATION_ARTIFACT_PIN_MISMATCH: "模型与加工版本不一致，请刷新后重试。",
	MODEL_REPRESENTATION_FIELDS_UNTRUSTED: "无法确认字段结构，暂不能生成可视化视图。",
	MODEL_REPRESENTATION_DYNAMIC_DEPENDENCY: "代码包含动态依赖，暂不能安全生成可视化视图。",
	MODEL_REPRESENTATION_DEPENDENCIES_UNTRUSTED: "无法确认上游依赖，暂不能生成可视化视图。",
	MODEL_REPRESENTATION_RUNTIME_EVIDENCE_STALE: "运行记录已过期，请重新编译后重试。",
	MODEL_REPRESENTATION_ADVANCED_REQUIRES_DBT_MANAGED: "当前模型尚无生成的代码内容。",
	MODEL_REPRESENTATION_SCHEMA_INVALID: "模型结构校验未通过，暂不能生成可视化视图。",
	SOURCE_FIELDS_UNVERIFIED: "dbt 模型未声明强制字段类型契约（contract.enforced 及列 data_type）",
	SOURCE_DEPENDENCY_DYNAMIC: "模型或上游包含动态 ref / source / Jinja 引用，需在代码模式维护",
	SOURCE_MACRO_DEPENDENCY_UNVERIFIED: "模型或上游包含宏调用，无法静态还原可视化结构",
	SOURCE_PACKAGE_MISSING: "模型引用了包内缺失的依赖模型或外部包",
	SOURCE_SEMANTICS_INCOMPLETE: "模型缺少类型、分层或粒度等业务语义声明",
	ODS_STRUCTURE_SOURCE_FREE: "作为贴源表结构导入，无需额外绑定外部物理源表",
	CUSTOM_MATERIALIZATION: "使用自定义物化方式，构建前请确认运行环境支持",
	SAFE_SQL_SUBSET: "SQL 满足可视化转换子集",
	SQL_AGGREGATION: "包含 SQL 聚合计算，保留在代码模式维护",
	SQL_WINDOW: "包含窗口函数（OVER），保留在代码模式维护",
	SQL_CASE: "包含条件分支表达式（CASE WHEN），保留在代码模式维护",
	SQL_MACRO: "包含 dbt / Jinja 宏表达式，保留在代码模式维护",
	SQL_CONSTANT: "包含常量投影表达式，保留在代码模式维护",
	SQL_COMPLEX_EXPRESSION: "包含复杂计算表达式，保留在代码模式维护",
	SQL_VALUES: "包含内联常量表（VALUES），保留在代码模式维护",
	SQL_UNION: "包含集合合并（UNION / INTERSECT / EXCEPT），保留在代码模式维护",
	SQL_CTE: "包含多层公共表表达式（WITH CTE），保留在代码模式维护",
	SQL_SUBQUERY: "包含嵌套子查询，保留在代码模式维护",
	SQL_DISTINCT: "包含去重查询（DISTINCT），保留在代码模式维护",
	SQL_HAVING: "包含聚合过滤（HAVING），保留在代码模式维护",
	SQL_ORDER_LIMIT: "包含排序或行数限制（ORDER BY / LIMIT），保留在代码模式维护",
	DBT_DRAFT_FILES_REQUIRED: "缺少可校验的 dbt 代码文件",
	DBT_DRAFT_PROJECT_UNSUPPORTED: "缺少有效的 dbt_project.yml 项目配置",
	DBT_DRAFT_STATIC_REFERENCE_UNSUPPORTED: "代码包含无法静态校验的动态引用",
	DBT_DRAFT_MODEL_REQUIRED: "未找到可编辑的 dbt 模型文件",
	DBT_DRAFT_CONFIG_INVALID: "dbt YAML 配置文件格式无法安全解析",
	DBT_DRAFT_JINJA_UNSUPPORTED: "包含受限的 Jinja 语句或非白名单宏调用",
	DBT_DRAFT_STATIC_VALIDATION_FAILED: "dbt 代码静态校验未通过",
};

const RAW_NODE_KIND_TEXT: Record<string, string> = {
	RAW_SQL: "SQL 源码",
	MACRO_SQL: "宏 SQL",
	RAW_CODE: "原始代码",
	COMPILED_CODE: "编译 SQL",
	PROJECT_FILE: "项目文件",
	MODEL: "模型脚本",
	SEED: "种子数据",
};

const RAW_ASCII_CODE_PATTERN = /^[A-Z][A-Z0-9_]{2,}$/;

export const rawNodeKindText = (kind?: string | null): string => {
	if (!kind) return "SQL 源码";
	return RAW_NODE_KIND_TEXT[kind] || (RAW_ASCII_CODE_PATTERN.test(kind) ? "SQL 源码" : kind);
};

export const modelingCapabilityReasonText = (reason: string) => {
	if (CAPABILITY_REASON_TEXT[reason]) return CAPABILITY_REASON_TEXT[reason];
	if (!reason || reason.startsWith("MODEL_REPRESENTATION_")) return "当前模型表示暂不可用。";
	if (RAW_ASCII_CODE_PATTERN.test(reason)) return "当前 SQL 结构保留为代码模式维护。";
	return reason;
};

export const modelingCapabilityReasonsText = (reasons: readonly string[]) =>
	Array.from(new Set(reasons.map(modelingCapabilityReasonText).filter(Boolean))).join("；");

export function resolveModelingModeAccess({
	view,
	canMaintain,
	allowedActions,
	capabilityReasons,
}: {
	view: ModelingWorkbenchView;
	canMaintain: boolean;
	allowedActions: readonly string[];
	capabilityReasons: readonly string[];
}): { access: ModelingModeAccess; reason: string } {
	const canEdit = view === "visual" ? allowedActions.includes("EDIT_MODEL") : allowedActions.includes("EDIT_IMPLEMENTATION");
	const canPreview = view === "visual" ? allowedActions.includes("OPEN_VISUAL") : allowedActions.includes("OPEN_CODE");
	if (canEdit && canMaintain) return { access: "EDIT", reason: "" };
	if (canPreview || canEdit) return { access: "PREVIEW", reason: canMaintain ? "当前模式仅可查看。" : "当前账号仅可查看。" };
	return { access: "BLOCKED", reason: modelingCapabilityReasonsText(capabilityReasons) || "当前模型不支持该表现模式。" };
}

/** New drafts have no server representation yet, so capability must not lock their visual form. */
export const isPersistedVisualReadOnly = (persisted: boolean, access: ModelingModeAccess) => persisted && access !== "EDIT";

export function normalizeWorkbenchView(params: URLSearchParams): {
	view: ModelingWorkbenchView;
	legacyAdvanced: boolean;
} {
	const legacyAdvanced = params.get("open") === "advanced";
	return { view: params.get("view") === "code" || legacyAdvanced ? "code" : "visual", legacyAdvanced };
}

export function updateWorkbenchView(params: URLSearchParams, view: ModelingWorkbenchView): URLSearchParams {
	const next = new URLSearchParams(params);
	next.set("view", view);
	next.delete("open");
	return next;
}
