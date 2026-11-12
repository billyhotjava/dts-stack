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
