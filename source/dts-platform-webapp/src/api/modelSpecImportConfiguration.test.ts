import { beforeEach, describe, expect, it, vi } from "vitest";

const post = vi.hoisted(() => vi.fn());
vi.mock("@/api/apiClient", () => ({ default: { post } }));

import {
	type ModelSpecImportPreviewRequest,
	previewModelSpecImport,
	submitModelSpecImportPreviewJob,
	submitModelSpecImportRepreviewJob,
} from "./modelSpecImportApi";

const reference = { stagedPackageId: "staged-id", hash: "a".repeat(64) };
const request = (count = 2000): ModelSpecImportPreviewRequest => ({
	stagedPackageId: "staged-id",
	inspectionProof: "proof",
	context: { planId: "plan", domainMappings: {}, sourceMappings: {} },
	selectedUniqueIds: Array.from({ length: count }, (_, i) => `model.demo.orders_${i}`),
	semanticOverrides: [],
	renameMappings: [],
});
beforeEach(() => post.mockReset());
describe("frozen import confirmation", () => {
	it("freezes the large selection once and submits a preview reference smaller than 10 KiB", async () => {
		post.mockResolvedValueOnce(reference).mockResolvedValueOnce({ jobId: "job" });
		const input = request();
		await submitModelSpecImportPreviewJob(input);
		expect(post.mock.calls[0][0]).toMatchObject({ url: "/modeling/model-spec-imports/configurations", data: input });
		const next = post.mock.calls[1][0];
		expect(next.data).toEqual({ configuration: reference });
		expect(JSON.stringify(next.data).length).toBeLessThan(10 * 1024);
		expect(next.data.selectedUniqueIds).toBeUndefined();
	});
	it("cannot submit a preview if freezing confirmation failed", async () => {
		post.mockRejectedValueOnce(new Error("configuration denied"));
		await expect(submitModelSpecImportPreviewJob(request())).rejects.toThrow("configuration denied");
		expect(post).toHaveBeenCalledTimes(1);
	});
	it("uses the same frozen protocol for synchronous previews", async () => {
		post.mockResolvedValueOnce(reference).mockResolvedValueOnce({ runId: "run" });
		await previewModelSpecImport(request(1));
		expect(post.mock.calls[1][0]).toMatchObject({ data: { configuration: reference } });
	});
	it("keeps the existing repreview request bound to its server-held run", async () => {
		post.mockResolvedValue({ jobId: "job" });
		await submitModelSpecImportRepreviewJob({ repreviewRunId: "run" });
		expect(post).toHaveBeenCalledTimes(1);
		expect(post.mock.calls[0][0].data).toEqual({ repreviewRunId: "run" });
	});
});
