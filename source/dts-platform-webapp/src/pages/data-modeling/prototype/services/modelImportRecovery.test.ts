import { beforeEach, expect, it, vi } from "vitest";
import { previewModelSpecImportReset, resetModelSpecImport } from "@/api/modelSpecImportApi";
import { executeArchivedImportRecovery, prepareArchivedImportRecovery, resetBlockerText } from "./modelImportRecovery";
vi.mock("@/api/modelSpecImportApi", () => ({ previewModelSpecImportReset: vi.fn(), resetModelSpecImport: vi.fn() }));
const scope = {
	planId: "plan",
	projectKey: "project",
	scopeChecksum: "checksum",
	items: [{ modelSpecId: "model", status: "PUBLISHED" }],
	blockers: [],
};
beforeEach(() => {
	vi.resetAllMocks();
	vi.mocked(previewModelSpecImportReset).mockResolvedValue(scope as any);
});
it("previews real deletion of imported published models without requiring rollback", async () => {
	expect((await prepareArchivedImportRecovery("plan", "project")).blockers).toEqual([]);
	await executeArchivedImportRecovery("plan", "project", "checksum", "operation");
	expect(resetModelSpecImport).toHaveBeenCalledWith(
		expect.objectContaining({ scopeChecksum: "checksum", reason: expect.stringContaining("保留数仓物理表") }),
		"import-recovery:operation:reset",
	);
});
it("refuses a changed scope", async () => {
	await expect(executeArchivedImportRecovery("plan", "project", "old", "operation")).rejects.toThrow("范围已发生变化");
	expect(resetModelSpecImport).not.toHaveBeenCalled();
});
it("explains running and externally referenced models", () => {
	expect(resetBlockerText({ code: "MODEL_IMPORT_RESET_RUNNING" } as any)).toContain("先停止或等待结束");
	expect(resetBlockerText({ code: "MODEL_IMPORT_RESET_EXTERNAL_REFERENCE" } as any)).toContain("解除引用");
});
