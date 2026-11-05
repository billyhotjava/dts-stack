// 导入预览与导入结果里的枚举值统一在这里换成中文；未知值原样显示，便于排查。

const ACTION_LABELS: Record<string, string> = {
	CREATE: "新建",
	UPDATE: "更新",
	SKIP: "跳过（内容相同）",
	CONFLICT: "冲突，需选择处理方式",
	BLOCKED: "不能导入",
};

const CONVERSION_MODE_LABELS: Record<string, string> = {
	DESIGNER_GENERATED: "平台设计生成",
	DBT_BACKED: "dbt 代码",
	BLOCKED: "—",
};

const RESULT_STATUS_LABELS: Record<string, string> = {
	CREATED: "已新建",
	UPDATED: "已更新",
	SKIPPED: "已跳过",
	FAILED: "失败",
	BLOCKED: "未导入",
	CANCELLED: "已取消",
};

const label = (labels: Record<string, string>, value: string | null | undefined) =>
	value ? labels[value] || value : "—";

export const importActionLabel = (action: string | null | undefined) => label(ACTION_LABELS, action);
export const importConversionModeLabel = (mode: string | null | undefined) => label(CONVERSION_MODE_LABELS, mode);
export const importResultStatusLabel = (status: string | null | undefined) => label(RESULT_STATUS_LABELS, status);
