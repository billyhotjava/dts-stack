import { beforeEach, describe, expect, it, vi } from "vitest";
import { prepareArchivedImportRecovery, executeArchivedImportRecovery, resetBlockerText } from "./modelImportRecovery";
import { previewModelSpecImportReset, resetModelSpecImport } from "@/api/modelSpecImportApi";
import { getReleaseCandidate, cancelReleaseCandidate } from "@/api/modelSpecApi";
vi.mock("@/api/modelSpecImportApi", () => ({ previewModelSpecImportReset: vi.fn(), resetModelSpecImport: vi.fn() }));
vi.mock("@/api/modelSpecApi", () => ({ getReleaseCandidate: vi.fn(), cancelReleaseCandidate: vi.fn() }));
const scope = (extra = {}) => ({
	planId: "plan",
	projectKey: "eqp",
	scopeChecksum: "scope",
	items: [{ modelSpecId: "model", name: "设备", dbtUniqueId: "model.eqp.device", status: "ARCHIVED", revision: 1 }],
	blockers: [],
	...extra,
});
const candidate = (extra = {}) => ({
	id: "build",
	planId: "plan",
	version: 2,
	status: "BUILD_FAILED",
	entries: [{ modelSpecId: "model" }],
	...extra,
});
beforeEach(() => {
	vi.resetAllMocks();
	vi.mocked(previewModelSpecImportReset).mockResolvedValue(scope() as never);
});
describe("archived import recovery", () => {
	it("refuses a scope containing active models", async () => {
		vi.mocked(previewModelSpecImportReset).mockResolvedValue(
			scope({ items: [{ modelSpecId: "model", status: "DRAFT" }] }) as never,
		);
		await expect(prepareArchivedImportRecovery("plan", "eqp")).rejects.toThrow("仍在使用");
		expect(cancelReleaseCandidate).not.toHaveBeenCalled();
	});
	it("loads a candidate pin only when its entire scope belongs to these archived models", async () => {
		vi.mocked(previewModelSpecImportReset).mockResolvedValue(
			scope({
				blockers: [{ code: "MODEL_IMPORT_RESET_ACTIVE_CANDIDATE", candidateId: "build", modelName: "设备" }],
			}) as never,
		);
		vi.mocked(getReleaseCandidate).mockResolvedValue(candidate() as never);
		const prepared = await prepareArchivedImportRecovery("plan", "eqp");
		expect(prepared.candidates).toHaveLength(1);
		expect(prepared.blockers).toEqual([]);
		vi.mocked(getReleaseCandidate).mockResolvedValue(candidate({ entries: [{ modelSpecId: "foreign" }] }) as never);
		expect((await prepareArchivedImportRecovery("plan", "eqp")).blockers.join()).toContain("其他模型");
		vi.mocked(getReleaseCandidate).mockResolvedValue(candidate({ status: "BUILDING" }) as never);
		expect((await prepareArchivedImportRecovery("plan", "eqp")).blockers.join()).toContain("构建中");
	});
	it("names the model and the batch state, lists each one once and counts the batches the reset expires", async () => {
		vi.mocked(previewModelSpecImportReset).mockResolvedValue(
			scope({
				blockers: [
					{ code: "MODEL_IMPORT_RESET_ACTIVE_CANDIDATE", candidateId: "a", modelName: "专利登记" },
					{ code: "MODEL_IMPORT_RESET_ACTIVE_CANDIDATE", candidateId: "b", modelName: "专利登记" },
					{ code: "MODEL_IMPORT_RESET_ACTIVE_CANDIDATE", candidateId: "failed", modelName: "专利类型" },
				],
				retiredCandidates: [
					{ code: "MODEL_IMPORT_RESET_RETIRES_CANDIDATE", candidateId: "trial", modelName: "专利状态" },
					{ code: "MODEL_IMPORT_RESET_RETIRES_CANDIDATE", candidateId: "trial", modelName: "专利类型" },
				],
			}) as never,
		);
		vi.mocked(getReleaseCandidate).mockImplementation(
			async (_plan, id) =>
				(id === "failed"
					? candidate({ id, status: "QUALITY_FAILED" })
					: candidate({ id, status: "REVIEW_PENDING" })) as never,
		);
		const prepared = await prepareArchivedImportRecovery("plan", "eqp");
		expect(prepared.blockers).toEqual(["专利登记：旧批次正在等待审核，请先在模型工作台处理。"]);
		expect(prepared.candidates.map((item) => item.id)).toEqual(["failed"]);
		expect(prepared.retiring).toBe(1);
	});
	it("never mutates when confirmation scope has drifted", async () => {
		vi.mocked(previewModelSpecImportReset).mockResolvedValue(scope({ scopeChecksum: "changed" }) as never);
		await expect(executeArchivedImportRecovery("plan", "eqp", "scope", "op")).rejects.toThrow("变化");
		expect(cancelReleaseCandidate).not.toHaveBeenCalled();
		expect(resetModelSpecImport).not.toHaveBeenCalled();
	});
	it("cancels safe old build pins before resetting and revalidates the remaining scope", async () => {
		vi.mocked(previewModelSpecImportReset)
			.mockResolvedValueOnce(
				scope({
					blockers: [{ code: "MODEL_IMPORT_RESET_ACTIVE_CANDIDATE", candidateId: "build", modelName: "设备" }],
				}) as never,
			)
			.mockResolvedValueOnce(scope() as never);
		vi.mocked(getReleaseCandidate).mockResolvedValue(candidate() as never);
		await executeArchivedImportRecovery("plan", "eqp", "scope", "op");
		expect(cancelReleaseCandidate).toHaveBeenCalledWith(
			"plan",
			expect.objectContaining({ id: "build", version: 2 }),
			"import-recovery:op:build",
			expect.any(String),
		);
		expect(resetModelSpecImport).toHaveBeenCalledWith(
			expect.objectContaining({ scopeChecksum: "scope" }),
			"import-recovery:op:reset",
		);
		expect(vi.mocked(cancelReleaseCandidate).mock.invocationCallOrder[0]).toBeLessThan(
			vi.mocked(resetModelSpecImport).mock.invocationCallOrder[0],
		);
	});
	it("does not reset after a cancellation conflict", async () => {
		vi.mocked(previewModelSpecImportReset).mockResolvedValue(
			scope({
				blockers: [{ code: "MODEL_IMPORT_RESET_ACTIVE_CANDIDATE", candidateId: "build", modelName: "设备" }],
			}) as never,
		);
		vi.mocked(getReleaseCandidate).mockResolvedValue(candidate() as never);
		vi.mocked(cancelReleaseCandidate).mockRejectedValue(new Error("版本冲突"));
		await expect(executeArchivedImportRecovery("plan", "eqp", "scope", "op")).rejects.toThrow("版本冲突");
		expect(resetModelSpecImport).not.toHaveBeenCalled();
	});
	it("names the batch, schedule or referring model that holds an archived model", async () => {
		const base = { modelSpecId: "model", modelName: "ods_patent_register", detail: "" };
		expect(resetBlockerText({ ...base, code: "MODEL_IMPORT_RESET_PUBLISHED", candidateId: "f24aac33-ab4c" })).toBe(
			"ods_patent_register：发布批次 f24aac33还包含本次范围以外的模型，请先在模型工作台回滚该发布。",
		);
		expect(resetBlockerText({ ...base, code: "MODEL_IMPORT_RESET_EXECUTION_BINDING" })).toContain("仍在调度计划中");
		expect(
			resetBlockerText({
				...base,
				code: "MODEL_IMPORT_RESET_EXTERNAL_REFERENCE",
				detail: "Referenced by model biz_dwd_other (0b37238f-d95e) outside this import",
			}),
		).toBe("ods_patent_register：被本次范围以外的模型 biz_dwd_other 引用，请先删除该引用。");
		vi.mocked(previewModelSpecImportReset).mockResolvedValue(
			scope({ blockers: [{ ...base, code: "MODEL_IMPORT_RESET_EXECUTION_BINDING" }] }) as never,
		);
		expect((await prepareArchivedImportRecovery("plan", "eqp")).blockers).toEqual([
			"ods_patent_register：仍在调度计划中，请先回滚它的发布。",
		]);
	});
});
