// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import type { ReleaseProgress } from "@/api/modelReleaseProgressApi";
const api = vi.hoisted(() => ({ progress: vi.fn(), build: vi.fn(), check: vi.fn() }));
vi.mock("@/api/modelReleaseProgressApi", () => ({
	getReleaseProgress: api.progress,
	startReleaseProgressBuild: api.build,
}));
vi.mock("@/api/modelSpecApi", () => ({ checkModels: api.check }));
vi.mock("./useModelingAccess", () => ({ useModelingAuthorization: () => ({ data: { canReleaseModels: true } }) }));
vi.mock("./DeliveryContainer", () => ({
	DeliveryContainer: ({ children, embedded }: any) => <section data-embedded={String(embedded)}>{children}</section>,
}));
vi.mock("./ModelModuleFactsPanel", () => ({ ModelModuleFactsPanel: () => <span>独立运行事实</span> }));
import { ModelPublishDialog } from "./ModelPublishDialog";
import { releaseSelectionProblem } from "./ModelReleaseProgressDialog";
const model = {
	id: "model-1",
	planId: "plan-1",
	name: "项目付款",
	revision: 2,
	checksum: "hash",
	compatibilityMode: "CANONICAL",
	contractVersion: 2,
} as ModelSpecView;
const progress = (): ReleaseProgress => ({
	environment: "dev",
	summary: "独立事实",
	primary: { action: "BUILD", label: "创建表结构", hint: null, candidateId: null, candidateVersion: null },
	models: [
		{
			modelSpecId: model.id,
			modelName: model.name,
			revision: 2,
			structure: "NONE",
			data: "NONE",
			waitingFor: [],
			candidateId: null,
			note: null,
		},
	],
});
let host: HTMLDivElement, root: Root;
beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	window.matchMedia ??= (media: string) => ({
		matches: false,
		media,
		onchange: null,
		addListener() {},
		removeListener() {},
		addEventListener() {},
		removeEventListener() {},
		dispatchEvent: () => false,
	});
	vi.clearAllMocks();
	host = document.createElement("div");
	document.body.append(host);
	root = createRoot(host);
	api.progress.mockResolvedValue(progress());
	api.build.mockResolvedValue({ started: true, structureBuild: null, progress: progress() });
});
afterEach(async () => {
	await act(async () => root.unmount());
	host.remove();
});
const clickBuild = async () => {
	const button = [...host.querySelectorAll("button")].find((item) => item.textContent === "创建表结构");
	expect(button).toBeDefined();
	await act(async () => button!.click());
};
it.each([false, true])("list and embedded wizard use the same structure command (embedded=%s)", async (embedded) => {
	await act(async () =>
		root.render(
			<ModelPublishDialog
				models={[model]}
				canMaintain
				step={embedded ? "verification" : undefined}
				onClose={() => {}}
			/>,
		),
	);
	expect(host.querySelector("section")?.dataset.embedded).toBe(String(embedded));
	await clickBuild();
	expect(api.build).toHaveBeenCalledWith("plan-1", expect.any(String), {
		environment: "dev",
		modelSpecIds: [model.id],
	});
	expect(host.textContent).toContain("数据计算需另行确认运行计划");
});
it("retains the same command identity when the first response is uncertain", async () => {
	api.build.mockRejectedValueOnce(new Error("network"));
	await act(async () => root.render(<ModelPublishDialog models={[model]} canMaintain onClose={() => {}} />));
	await clickBuild();
	await clickBuild();
	expect(api.build.mock.calls[0][1]).toBe(api.build.mock.calls[1][1]);
});
it("shows a failed data run without offering another structure build when structures are ready", async () => {
	const value = progress();
	value.primary.action = "NONE";
	value.primary.label = "表结构已就绪";
	value.models[0].structure = "READY";
	value.models[0].data = "FAILED";
	value.models[0].progress = {
		state: "NEEDS_ATTENTION", reasonCode: "MODEL_BUILD_FAILED", message: "运行未完成",
		taskId: null, executionId: null, upstreams: [], observedAt: null,
	};
	api.progress.mockResolvedValue(value);
	await act(async () => root.render(<ModelPublishDialog models={[model]} canMaintain onClose={() => {}} />));
	expect(host.textContent).toContain("运行未完成");
	expect([...host.querySelectorAll("button")].find((item) => item.textContent === "表结构已就绪")?.disabled).toBe(true);
});
it("shows the ODS receipt without a contradictory data-run status", async () => {
	const value = progress();
	value.models[0].structure = "READY";
	value.models[0].progress = {
		state: "READY", reasonCode: "ODS_DATA_READY", message: "接入成功",
		taskId: 48, executionId: 8, upstreams: [], observedAt: null,
	};
	api.progress.mockResolvedValue(value);
	await act(async () => root.render(<ModelPublishDialog models={[model]} canMaintain onClose={() => {}} />));
	expect(host.textContent).toContain("接入成功");
	expect(host.textContent).not.toContain("尚未运行");
});
it("keeps historical and cross-plan selections out of the write entry", () => {
	expect(releaseSelectionProblem([{ ...model, compatibilityMode: "LEGACY" } as ModelSpecView])).toContain("历史只读");
	expect(releaseSelectionProblem([model, { ...model, id: "other", planId: "other-plan" }])).toContain("同一规划");
});
