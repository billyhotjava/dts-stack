import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { deleteModelSpec, previewModelDeletion } from "@/api/modelSpecApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { type CatalogActionOptions, useCatalogActions } from "./useCatalogActions";

vi.mock("react", () => ({ useCallback: (callback: unknown) => callback }));
vi.mock("@/api/modelSpecApi", () => ({ previewModelDeletion: vi.fn(), deleteModelSpec: vi.fn() }));
vi.mock("@/api/dimensionDefinitionApi", () => ({}));
vi.mock("./services/modelWorkbenchService", () => ({}));
vi.mock("./services/planningProjectionService", () => ({
	normalizeModelingRequestFailure: (error: { response?: { data?: { errorCode?: string } } }, message: string) => ({
		kind: "request",
		message,
		code: error.response?.data?.errorCode,
	}),
}));

const model = {
	id: "model-1",
	name: "失败模型",
	status: "DRAFT",
	compatibilityMode: "CANONICAL",
	revision: 3,
	checksum: "checksum-3",
} as ModelSpecView;
const pins = { id: model.id, revision: model.revision, checksum: model.checksum };
const failure = (errorCode: string) => ({ response: { status: 409, data: { errorCode } } });

describe("removing a model with delivery history", () => {
	let options: CatalogActionOptions;
	const confirm = vi.fn();

	beforeEach(() => {
		vi.resetAllMocks();
		confirm.mockReturnValue(true);
		vi.mocked(previewModelDeletion).mockResolvedValue({
			modelCount: 1,
			taskCount: 2,
			runCount: 7,
		});
		vi.stubGlobal("window", { confirm });
		options = {
			navigate: vi.fn(),
			canMaintain: true,
			ownerId: "owner",
			savingRef: { current: false },
			confirmDiscard: () => true,
			selectedModelId: model.id,
			selectedDimensionId: "",
			replaceDraft: vi.fn(),
			syncWorkbenchUrl: vi.fn(),
			requestedModelIdRef: { current: model.id },
			requestedDimensionIdRef: { current: "" },
			show: vi.fn(),
			setSaving: vi.fn(),
			setFailure: vi.fn(),
			reload: vi.fn().mockResolvedValue(undefined),
		};
	});

	afterEach(() => vi.unstubAllGlobals());

	it("opens a model relationship graph in that model's own plan", () => {
		useCatalogActions(options).goToGraph({ ...model, planId: "foreign-plan" });
		const url = new URL(vi.mocked(options.navigate).mock.calls[0][0], "http://localhost");
		expect(url.searchParams.get("planId")).toBe("foreign-plan");
		expect(url.searchParams.get("query")).toBe(model.name);
	});

	it("opens an unplanned model graph without a plan filter", () => {
		useCatalogActions(options).goToGraph({ ...model, planId: null });
		const url = new URL(vi.mocked(options.navigate).mock.calls[0][0], "http://localhost");
		expect(url.searchParams.has("planId")).toBe(false);
		expect(url.searchParams.get("query")).toBe(model.name);
	});

	it.each(["DRAFT", "PUBLISHED"] as const)(
		"permanently deletes a %s model after previewing affected tasks",
		async (status) => {
			await useCatalogActions(options).removeModel({ ...model, status });
			expect(previewModelDeletion).toHaveBeenCalledWith(model.id);
			expect(deleteModelSpec).toHaveBeenCalledWith(pins);
			expect(confirm).toHaveBeenCalledOnce();
			expect(confirm.mock.calls[0][0]).toContain("2 个加工任务和 7 条加工运行记录");
			expect(confirm.mock.calls[0][0]).toContain("数仓物理表和数据保留");
			expect(confirm.mock.calls[0][0]).toContain("接入任务会在结束后清理");
			expect(options.show).toHaveBeenCalledWith("模型已删除：失败模型");
		},
	);
	it("does not delete or change selection when confirmation is cancelled", async () => {
		confirm.mockReturnValue(false);
		await useCatalogActions(options).removeModel(model);
		expect(deleteModelSpec).not.toHaveBeenCalled();
		expect(options.requestedModelIdRef.current).toBe(model.id);
		expect(options.reload).not.toHaveBeenCalled();
		expect(options.savingRef.current).toBe(false);
	});
	it.each([
		["MODEL_SPEC_DELETE_REFERENCED", "解除对该模型的依赖"],
		["MODEL_SPEC_DELETE_RUNNING", "先停止或等待结束"],
		["MODEL_SPEC_REVISION_CONFLICT", "刷新列表后"],
	])("keeps selection and explains %s", async (code, hint) => {
		vi.mocked(deleteModelSpec).mockRejectedValue(failure(code));
		await useCatalogActions(options).removeModel(model);
		expect(options.setFailure).toHaveBeenLastCalledWith(
			expect.objectContaining({ code, message: expect.stringContaining(hint) }),
		);
		expect(options.show).not.toHaveBeenCalled();
		expect(options.savingRef.current).toBe(false);
		expect(options.requestedModelIdRef.current).toBe(model.id);
	});
	it("never asks for confirmation when preview fails", async () => {
		vi.mocked(previewModelDeletion).mockRejectedValue(failure("MODEL_SPEC_DELETE_RUNNING"));
		await useCatalogActions(options).removeModel(model);
		expect(confirm).not.toHaveBeenCalled();
		expect(deleteModelSpec).not.toHaveBeenCalled();
	});
	it("does not report a successful deletion as failed when refreshing fails", async () => {
		vi.mocked(options.reload).mockRejectedValue(new Error("refresh failed"));
		await useCatalogActions(options).removeModel(model);
		expect(options.show).toHaveBeenCalledWith("模型已删除：失败模型");
		expect(options.setFailure).toHaveBeenLastCalledWith(
			expect.objectContaining({ message: "模型已删除，但列表刷新失败，请手动刷新。" }),
		);
	});
});
