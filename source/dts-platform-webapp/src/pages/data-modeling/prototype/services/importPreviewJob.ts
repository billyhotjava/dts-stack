import {
	getModelSpecImportPreviewJob,
	getModelSpecImportPreviewRun,
	type ModelSpecImportPreview,
	type ModelSpecImportPreviewJob,
	type ModelSpecImportPreviewRequest,
	type ModelSpecImportRepreviewRequest,
	previewModelSpecImport,
	submitModelSpecImportPreviewJob,
	submitModelSpecImportRepreviewJob,
} from "@/api/modelSpecImportApi";

export const PREVIEW_JOB_POLL_INTERVAL_MS = 2_000;

export class PreviewJobCancelled extends Error {
	constructor() {
		super("导入预览已取消");
	}
}

type Hooks = {
	onJob?: (job: ModelSpecImportPreviewJob) => void;
	isStopped?: () => boolean;
	sleep?: (ms: number) => Promise<void>;
};

const defaultSleep = (ms: number) => new Promise<void>((resolve) => window.setTimeout(resolve, ms));

/** Without the job endpoint (older server or jobs disabled) the preview runs synchronously as before. */
function jobsUnavailable(error: unknown): boolean {
	const failure = error as { response?: { status?: number; data?: { data?: unknown; code?: unknown } } } | null;
	const status = failure?.response?.status;
	const body = failure?.response?.data;
	const code = String((body as { data?: unknown })?.data ?? (body as { code?: unknown })?.code ?? "");
	return status === 404 || status === 405 || code === "MODEL_IMPORT_PREVIEW_JOBS_DISABLED";
}

/** Follows a submitted or resumed job until it ends; a successful job yields its persisted preview run. */
export async function followPreviewJob(jobId: string, hooks: Hooks = {}): Promise<ModelSpecImportPreview> {
	const sleep = hooks.sleep || defaultSleep;
	for (;;) {
		const job = await getModelSpecImportPreviewJob(jobId);
		hooks.onJob?.(job);
		if (job.status === "SUCCEEDED" && job.runId) return getModelSpecImportPreviewRun(job.runId);
		if (job.status === "CANCELLED") throw new PreviewJobCancelled();
		if (job.status === "FAILED") throw new Error(job.errorMessage || "导入预览生成失败，请重新预览");
		if (hooks.isStopped?.()) throw new PreviewJobCancelled();
		await sleep(PREVIEW_JOB_POLL_INTERVAL_MS);
	}
}

/**
 * S106 F4-T02: a preview runs as a background job so a large package survives the proxy timeout and a page reload;
 * the job id is reported first so the caller can keep it in the URL and resume it.
 */
export async function runPreviewJob(
	request: ModelSpecImportPreviewRequest | ModelSpecImportRepreviewRequest,
	hooks: Hooks = {},
): Promise<ModelSpecImportPreview> {
	let job: ModelSpecImportPreviewJob;
	try {
		job =
			"repreviewRunId" in request
				? await submitModelSpecImportRepreviewJob(request)
				: await submitModelSpecImportPreviewJob(request);
	} catch (error) {
		if (!("repreviewRunId" in request) && jobsUnavailable(error)) return previewModelSpecImport(request);
		throw error;
	}
	hooks.onJob?.(job);
	return followPreviewJob(job.jobId, hooks);
}

export const isActivePreviewJob = (job: Pick<ModelSpecImportPreviewJob, "status">) =>
	job.status === "QUEUED" || job.status === "RUNNING";

export function previewJobProgressText(job: ModelSpecImportPreviewJob | null): string {
	if (!job) return "正在提交预览…";
	if (job.status === "QUEUED") return "预览排队中…";
	return job.total ? `正在生成预览：${job.done} / ${job.total} 个模型` : "正在生成预览…";
}
