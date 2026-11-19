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
	deployedRevision?: number | null;
};

export const MODEL_CURRENT_PROGRESS_LABELS: Record<ModelCurrentProgressState, string> = {
    NOT_READY: "草稿", PROCESSING: "构建中", READY: "构建完成", NEEDS_ATTENTION: "构建失败",
};

export function modelCurrentProgressLabel(state: ModelCurrentProgressState | null | undefined): string {
    return state ? MODEL_CURRENT_PROGRESS_LABELS[state] || "构建失败" : "构建失败";
}
