/** Execution state is distinct from whether a cancellation command was accepted. */
const normalize = (status?: string) =>
	String(status || "")
		.trim()
		.toLowerCase();

const presentations: Record<string, { color: string; text: string }> = {
	pending: { color: "processing", text: "等待准备" },
	preparing: { color: "processing", text: "准备中" },
	queued: { color: "processing", text: "排队中" },
	running: { color: "processing", text: "运行中" },
	cancel_requested: { color: "warning", text: "取消中" },
	cancelled: { color: "default", text: "已取消" },
	canceled: { color: "default", text: "已取消" },
	success: { color: "success", text: "成功" },
	failed: { color: "error", text: "失败" },
	error: { color: "error", text: "错误" },
	timeout: { color: "warning", text: "超时" },
};

export const executionStatusPresentation = (status?: string) =>
	presentations[normalize(status)] || { color: "default", text: status || "未记录" };

export const isExecutionInProgress = (status?: string) =>
	["pending", "preparing", "queued", "running", "cancel_requested"].includes(normalize(status));

export const executionExplanation = (message?: string | null) =>
	String(message || "").replace(
		/^(?:(?:CANCEL|MODEL_REFRESH|RESOURCE|INGESTION_EXECUTOR|RUNTIME_WRITER|SHARED_TARGET|EXECUTION_WINDOW|RETRY_MODE|TASK_CONCURRENCY|SOURCE_CONCURRENCY|PROJECT_CONCURRENCY|PREPARATION|FILE_SOURCE|GOVERNANCE_QUEUE)_[A-Z_]+|FILE_TARGET_SOURCE_CONFIRMATION_REQUIRED|FILE_BATCH_ALREADY_IMPORTED)[:：]\s*/,
		"",
	);
