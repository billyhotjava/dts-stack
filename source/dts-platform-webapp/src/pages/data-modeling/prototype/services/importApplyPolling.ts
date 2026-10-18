import { getModelSpecImportApplyResult, type ModelSpecImportApplyResult } from "@/api/modelSpecImportApi";

export const APPLY_POLL_INTERVAL_MS = 2_000;

type Hooks = {
	onResult: (result: ModelSpecImportApplyResult) => void;
	onError?: (error: unknown) => void;
	isStopped?: () => boolean;
	sleep?: (ms: number) => Promise<void>;
};

const defaultSleep = (ms: number) => new Promise<void>((resolve) => window.setTimeout(resolve, ms));

/** A transient request failure does not end progress tracking; terminal results and access errors do. */
export async function followApplyResult(runId: string, hooks: Hooks): Promise<void> {
	const sleep = hooks.sleep || defaultSleep;
	while (!hooks.isStopped?.()) {
		await sleep(APPLY_POLL_INTERVAL_MS);
		if (hooks.isStopped?.()) return;
		try {
			const result = await getModelSpecImportApplyResult(runId);
			if (hooks.isStopped?.()) return;
			hooks.onResult(result);
			if (result.status !== "RUNNING") return;
		} catch (error) {
			if (hooks.isStopped?.()) return;
			hooks.onError?.(error);
			const status = Number((error as { response?: { status?: number } } | null)?.response?.status || 0);
			if (status > 0 && status < 500 && status !== 408 && status !== 429) return;
		}
	}
}
