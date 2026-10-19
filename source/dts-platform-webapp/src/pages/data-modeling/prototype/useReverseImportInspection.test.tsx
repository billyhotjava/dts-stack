// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { DbtArchiveInspection, ModelSpecImportPreviewJob } from "@/api/modelSpecImportApi";

const api = vi.hoisted(() => ({
	getImportInspectionJob: vi.fn(),
	getImportInspectionResult: vi.fn(),
	listImportInspections: vi.fn(),
	submitImportInspection: vi.fn(),
	cancelImportInspection: vi.fn(),
}));
vi.mock("@/api/modelImportInspectionJobsApi", () => api);

import { useReverseImportInspection } from "./useReverseImportInspection";

let root: Root;
let container: HTMLDivElement;
let current: ReturnType<typeof useReverseImportInspection>;
const complete = vi.fn(),
	begin = vi.fn(),
	error = vi.fn(),
	busy = vi.fn();
const result = { stagedPackageId: "staged", package: { models: [] } } as unknown as DbtArchiveInspection;
const job = (status: string) =>
	({ jobId: "job", planId: "plan", status, done: 0, total: 1 }) as ModelSpecImportPreviewJob;
function Harness() {
	current = useReverseImportInspection({
		planId: "plan",
		onBegin: begin,
		onComplete: complete,
		onError: error,
		onBusy: busy,
	});
	return null;
}
async function mount(path = "/?importInspectionJobId=job") {
	await act(async () => {
		root.render(
			<MemoryRouter initialEntries={[path]}>
				<Harness />
			</MemoryRouter>,
		);
	});
}
beforeEach(() => {
	vi.clearAllMocks();
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	api.listImportInspections.mockResolvedValue([]);
	api.getImportInspectionResult.mockResolvedValue(result);
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});
afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	vi.useRealTimers();
});

describe("recoverable archive inspection", () => {
	it("resumes from the URL and retrieves the server-staged result", async () => {
		api.getImportInspectionJob.mockResolvedValue(job("SUCCEEDED"));
		await mount();
		expect(api.getImportInspectionJob).toHaveBeenCalledWith("job");
		expect(begin).toHaveBeenCalledWith("plan");
		expect(complete).toHaveBeenCalledWith(result);
		expect(current.jobId).toBe("");
		expect(busy).toHaveBeenLastCalledWith(false);
	});
	it("does not deliver a late response after leaving the page", async () => {
		let resolve: (job: ModelSpecImportPreviewJob) => void = () => {};
		api.getImportInspectionJob.mockReturnValue(
			new Promise<ModelSpecImportPreviewJob>((done) => {
				resolve = done;
			}),
		);
		await mount();
		await act(async () => root.unmount());
		root = createRoot(container);
		await act(async () => resolve(job("SUCCEEDED")));
		expect(complete).not.toHaveBeenCalled();
		expect(api.getImportInspectionResult).not.toHaveBeenCalled();
	});
	it("polls an active job and completes it once", async () => {
		vi.useFakeTimers();
		api.getImportInspectionJob.mockResolvedValueOnce(job("QUEUED")).mockResolvedValueOnce(job("SUCCEEDED"));
		await mount();
		await act(async () => {
			await vi.advanceTimersByTimeAsync(1500);
		});
		expect(complete).toHaveBeenCalledTimes(1);
		expect(begin).toHaveBeenCalledTimes(1);
	});
	it("clears an expired result reference so a fresh upload remains possible", async () => {
		api.getImportInspectionJob.mockResolvedValue(job("SUCCEEDED"));
		api.getImportInspectionResult.mockRejectedValue({ response: { status: 410 } });
		await mount();
		expect(error).toHaveBeenCalledTimes(1);
		expect(current.jobId).toBe("");
	});
});

it.each([403, 404])("releases an unavailable job reference after HTTP %s", async (status) => {
	vi.useFakeTimers();
	api.getImportInspectionJob.mockRejectedValue({ response: { status } });
	await mount();
	await act(async () => {
		await vi.advanceTimersByTimeAsync(10000);
	});
	expect(current.jobId).toBe("");
	expect(api.getImportInspectionJob).toHaveBeenCalledTimes(1);
	expect(error).toHaveBeenCalledTimes(1);
});
it("releases a failed job instead of polling its terminal state forever", async () => {
	vi.useFakeTimers();
	api.getImportInspectionJob.mockResolvedValue(job("FAILED"));
	await mount();
	await act(async () => {
		await vi.advanceTimersByTimeAsync(10000);
	});
	expect(current.jobId).toBe("");
	expect(api.getImportInspectionJob).toHaveBeenCalledTimes(1);
	expect(error).toHaveBeenCalledTimes(1);
});
it("retries a temporary service failure and recovers the same job", async () => {
	vi.useFakeTimers();
	api.getImportInspectionJob.mockRejectedValueOnce({ response: { status: 503 } }).mockResolvedValue(job("SUCCEEDED"));
	await mount();
	expect(current.jobId).toBe("job");
	await act(async () => {
		await vi.advanceTimersByTimeAsync(5000);
	});
	expect(current.jobId).toBe("");
	expect(complete).toHaveBeenCalledTimes(1);
});
