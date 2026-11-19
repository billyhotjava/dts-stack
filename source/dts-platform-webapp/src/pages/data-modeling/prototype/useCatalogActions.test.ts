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
			expect(previewModelDeletion).toHaveBeenCalledWith([model.id]);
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

	describe("deleting several selected models", () => {
		const upstream = { ...model, id: "upstream", name: "上游模型", revision: 1, checksum: "c-up" } as ModelSpecView;
		const downstream = { ...model, id: "downstream", name: "下游模型", revision: 2, checksum: "c-down" } as ModelSpecView;
		const running = { ...model, id: "running", name: "运行中模型", revision: 4, checksum: "c-run" } as ModelSpecView;

		it("previews the whole selection once and asks for one confirmation with its totals", async () => {
			vi.mocked(previewModelDeletion).mockResolvedValue({ modelCount: 2, taskCount: 3, runCount: 9 });
			await useCatalogActions(options).removeModels([upstream, downstream]);
			expect(previewModelDeletion).toHaveBeenCalledOnce();
			expect(previewModelDeletion).toHaveBeenCalledWith([upstream.id, downstream.id]);
			expect(confirm).toHaveBeenCalledOnce();
			expect(confirm.mock.calls[0][0]).toContain("所选 2 个模型");
			expect(confirm.mock.calls[0][0]).toContain("合计 3 个");
			expect(confirm.mock.calls[0][0]).toContain("9 条加工运行记录");
			expect(confirm.mock.calls[0][0]).not.toContain("重复计算");
			expect(confirm.mock.calls[0][0]).toContain("数仓物理表和数据保留");
			expect(deleteModelSpec).toHaveBeenCalledTimes(2);
			expect(options.show).toHaveBeenCalledWith("已删除 2 个模型");
			expect(options.reload).toHaveBeenCalledOnce();
			expect(options.setFailure).toHaveBeenLastCalledWith(null);
		});

		it("deletes a selected upstream model after its selected downstream model is gone", async () => {
			let downstreamDeleted = false;
			vi.mocked(deleteModelSpec).mockImplementation(async (token) => {
				if (token.id === upstream.id && !downstreamDeleted) throw failure("MODEL_SPEC_DELETE_REFERENCED");
				if (token.id === downstream.id) downstreamDeleted = true;
				return undefined as never;
			});
			await useCatalogActions(options).removeModels([upstream, downstream]);
			expect(vi.mocked(deleteModelSpec).mock.calls.map(([token]) => token.id)).toEqual([
				upstream.id,
				downstream.id,
				upstream.id,
			]);
			expect(options.show).toHaveBeenCalledWith("已删除 2 个模型");
			expect(options.setFailure).toHaveBeenLastCalledWith(null);
		});

		it("reports the models that stay and does not retry other failures", async () => {
			vi.mocked(deleteModelSpec).mockImplementation(async (token) => {
				if (token.id === running.id) throw failure("MODEL_SPEC_DELETE_RUNNING");
				return undefined as never;
			});
			await useCatalogActions(options).removeModels([downstream, running]);
			expect(deleteModelSpec).toHaveBeenCalledTimes(2);
			expect(options.show).toHaveBeenCalledWith("模型已删除：下游模型");
			expect(options.setFailure).toHaveBeenLastCalledWith(
				expect.objectContaining({
					message: expect.stringContaining("1 个模型未删除，仍保留勾选：「运行中模型」相关任务正在运行或等待派发"),
				}),
			);
		});

		it("explains a reference from an unselected model instead of showing an empty model name", async () => {
			vi.mocked(previewModelDeletion).mockRejectedValue(failure("MODEL_SPEC_DELETE_REFERENCED"));
			await useCatalogActions(options).removeModels([upstream, downstream]);
			expect(confirm).not.toHaveBeenCalled();
			expect(deleteModelSpec).not.toHaveBeenCalled();
			const message = vi.mocked(options.setFailure).mock.lastCall?.[0]?.message;
			expect(message).toContain("未勾选的其他模型引用");
			expect(message).not.toContain("「」");
		});

		it("deletes nothing when the preview fails", async () => {
			vi.mocked(previewModelDeletion).mockRejectedValue(failure("MODEL_SPEC_DELETE_RUNNING"));
			await useCatalogActions(options).removeModels([downstream, running]);
			expect(confirm).not.toHaveBeenCalled();
			expect(deleteModelSpec).not.toHaveBeenCalled();
			expect(options.savingRef.current).toBe(false);
		});
	});
});
