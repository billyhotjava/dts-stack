/** Four user-facing states. Structure, execution and publication facts remain in their existing DTOs. */
export type ModelCurrentProgressState = "NOT_READY" | "PROCESSING" | "READY" | "NEEDS_ATTENTION";

export type ModelCurrentProgress = {
	state: ModelCurrentProgressState;
	reasonCode: string;
	message: string;
	taskId: number | null;
	executionId: number | null;
	upstreams: Array<{
		modelSpecId: string;
		tableName: string;
		state: ModelCurrentProgressState;
		reasonCode: string;
		message: string;
		taskId: number | null;
		executionId: number | null;
	}>;
	observedAt: string | null;
};

export const MODEL_CURRENT_PROGRESS_LABELS: Record<ModelCurrentProgressState, string> = {
    NOT_READY: "未就绪", PROCESSING: "处理中", READY: "已就绪", NEEDS_ATTENTION: "需处理",
};

export function modelCurrentProgressLabel(state: ModelCurrentProgressState | null | undefined): string {
    return state ? MODEL_CURRENT_PROGRESS_LABELS[state] || "需处理" : "需处理";
}
