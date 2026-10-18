// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from "vitest";
import { followPreviewJob, PreviewJobCancelled, previewJobProgressText, runPreviewJob } from "./importPreviewJob";
import { exportApplyResultsCsv } from "./importResultExport";

const api = vi.hoisted(() => ({ submit: vi.fn(), get: vi.fn(), run: vi.fn(), sync: vi.fn() }));
vi.mock("@/api/modelSpecImportApi", () => ({
	submitModelSpecImportPreviewJob: api.submit,
	getModelSpecImportPreviewJob: api.get,
	getModelSpecImportPreviewRun: api.run,
	previewModelSpecImport: api.sync,
}));

const job = (status: string, extra: Record<string, unknown> = {}) => ({
	jobId: "job-1",
	planId: "p",
	status,
	done: 0,
	total: 0,
	...extra,
});
const noSleep = () => Promise.resolve();

describe("preview jobs (S106 F4-T02)", () => {
	beforeEach(() => vi.clearAllMocks());

	it("submits, reports progress and returns the persisted preview run", async () => {
		api.submit.mockResolvedValue(job("QUEUED"));
		api.get
			.mockResolvedValueOnce(job("RUNNING", { done: 3, total: 10 }))
			.mockResolvedValueOnce(job("SUCCEEDED", { runId: "run-1", done: 10, total: 10 }));
		api.run.mockResolvedValue({ runId: "run-1", items: [] });
		const seen: string[] = [];

		const preview = await runPreviewJob({} as never, {
			onJob: (current) => seen.push(previewJobProgressText(current)),
			sleep: noSleep,
		});

		expect(preview).toEqual({ runId: "run-1", items: [] });
		expect(api.run).toHaveBeenCalledWith("run-1");
		expect(seen).toEqual(["预览排队中…", "正在生成预览：3 / 10 个模型", "正在生成预览：10 / 10 个模型"]);
	});

	it("surfaces failures and cancellation, and falls back to a synchronous preview on older servers", async () => {
		api.get.mockResolvedValueOnce(job("FAILED", { errorMessage: "规划不可导入" }));
		await expect(followPreviewJob("job-1", { sleep: noSleep })).rejects.toThrow("规划不可导入");

		api.get.mockResolvedValueOnce(job("CANCELLED"));
		await expect(followPreviewJob("job-1", { sleep: noSleep })).rejects.toBeInstanceOf(PreviewJobCancelled);

		api.get.mockResolvedValueOnce(job("RUNNING"));
		await expect(followPreviewJob("job-1", { sleep: noSleep, isStopped: () => true })).rejects.toBeInstanceOf(
			PreviewJobCancelled,
		);

		api.submit.mockRejectedValueOnce({ response: { status: 404 } });
		api.sync.mockResolvedValue({ runId: "sync-run" });
		await expect(runPreviewJob({} as never, { sleep: noSleep })).resolves.toEqual({ runId: "sync-run" });

		api.submit.mockRejectedValueOnce({
			response: { status: 422, data: { data: "MODEL_IMPORT_PREVIEW_JOBS_DISABLED" } },
		});
		await expect(runPreviewJob({} as never, { sleep: noSleep })).resolves.toEqual({ runId: "sync-run" });

		api.submit.mockRejectedValueOnce({ response: { status: 429 } });
		await expect(runPreviewJob({} as never, { sleep: noSleep })).rejects.toEqual({ response: { status: 429 } });
	});
});

describe("apply result export (S106 F4-T03)", () => {
	it("writes one escaped row per model with issue codes", () => {
		const csv = exportApplyResultsCsv([
			{ dbtUniqueId: "model.pm.a", status: "CREATED", modelSpecId: "m-1", revision: 1, artifactCount: 0, issues: [] },
			{
				dbtUniqueId: "=model.pm.b",
				status: "BLOCKED",
				artifactCount: 0,
				issues: [{ code: "MODEL_IMPORT_APPLY_CANCELLED", message: "已取消" }],
			},
		] as never);
		expect(csv.startsWith("﻿unique_id,status,model_spec_id,revision,issue_codes,issue_messages")).toBe(true);
		expect(csv).toContain("model.pm.a,CREATED,m-1,1,,");
		expect(csv).toContain("'=model.pm.b,BLOCKED,,,MODEL_IMPORT_APPLY_CANCELLED,已取消");
	});
});
