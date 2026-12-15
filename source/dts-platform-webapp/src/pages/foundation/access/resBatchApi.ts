import api from "@/api/apiClient";
import { ingestionTaskAPI } from "@/api/ingestion";

export const resStates = {
	DRAFT: "待准入",
	ACCEPTED: "已受理",
	QUEUED: "排队中",
	RUNNING: "执行中",
	VERIFYING: "待核验",
	VERIFIED: "成功",
	FAILED: "失败",
	ISOLATED: "已隔离",
	CANCELLED: "已撤销",
};
export type ResBatchItem = {
	taskId: number;
	fileId: string;
	fileName: string;
	caseKey: string;
	revisionId: string;
	state: keyof typeof resStates;
	executionId?: number;
	rows?: number;
	reason?: string;
};
export const resBatchApi = {
	async read(batchId: string): Promise<ResBatchItem[]> {
		const data = await api.get<{ batchId: string; items: ResBatchItem[] }>({
			url: `/ingestion/res-batches/${batchId}`,
		});
		if (
			data?.batchId !== batchId ||
			!Array.isArray(data.items) ||
			data.items.some((row) => !Number.isSafeInteger(row.taskId) || !(row.state in resStates))
		) {
			throw new Error("批次与任务编号不匹配");
		}
		return data.items;
	},
	async reconcile(taskId: number, executionId: number) {
		return api.post<{ state: ResBatchItem["state"]; rows: number }>({
			url: `/ingestion/tasks/${taskId}/executions/${executionId}/res-reconcile`,
		});
	},
	async retry(row: ResBatchItem) {
		if (row.state !== "FAILED" || !row.executionId) throw new Error("请先核对失败执行编号");
		return ingestionTaskAPI.retryExecutionAsync(
			row.taskId,
			row.executionId,
			{ mode: "FAILED_ONLY" },
			`res-retry-${row.taskId}-${row.executionId}`,
		);
	},
	async resume(row: ResBatchItem) {
		if (row.executionId || (row.state !== "ACCEPTED" && row.state !== "DRAFT")) throw new Error("请先核对原执行记录");
		if (row.state === "DRAFT") await ingestionTaskAPI.admitTask(row.taskId);
		return ingestionTaskAPI.executeTaskAsync(row.taskId, `res-${row.taskId}-${row.fileId}`);
	},
};
