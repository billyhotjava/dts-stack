// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";
import type { ModelRecomputePreview, ModelRunSelection } from "@/api/modelRunPlanApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelRecomputePreviewAction } from "./ModelRecomputePreviewAction";
import { ModelTaskSyncAction } from "./ModelTaskSyncAction";

const api = vi.hoisted(() => ({
	workspace: vi.fn(),
	preview: vi.fn(),
	configureRun: vi.fn(),
	runReceipt: vi.fn(),
	publications: vi.fn(),
	defaultPreview: vi.fn(),
	syncDefault: vi.fn(),
}));
vi.mock("@/api/modelSpecApi", () => ({
	getPlanExecutionWorkspace: api.workspace,
	listPlanExecutionPublications: api.publications,
}));
vi.mock("@/api/planExecutionDefaultApi", () => ({
	getPlanningDefaultPreview: api.defaultPreview,
	syncPlanningDefault: api.syncDefault,
}));
vi.mock("@/api/modelRunPlanApi", () => ({ getModelRecomputePreview: api.preview }));
vi.mock("@/pages/ops/ModelRunPlanDialog", () => ({
	ModelRunPlanDialog: ({
		bindingId,
		selection,
		onClose,
		onSubmitted,
	}: {
		bindingId: string;
		selection: ModelRunSelection;
		onClose: () => void;
		onSubmitted: (result: unknown) => void;
	}) => {
		api.configureRun(bindingId, selection);
		return (
			<>
				<button type="button" onClick={onClose}>
					返回预览
				</button>
				<button type="button" onClick={() => onSubmitted(api.runReceipt())}>
					提交计划
				</button>
			</>
		);
	},
}));

const selected = [
	{ id: "chosen", planId: "plan", name: "本次选中模型", modelType: "FACT", layer: "DWD" },
	{ id: "outside", planId: "plan", name: "其他加工任务的模型", modelType: "FACT", layer: "DWD" },
	{ id: "blocked", planId: "plan", name: "任务版本落后的模型", modelType: "FACT", layer: "DWD" },
] as ModelSpecView[];
const tasks = [
	{ id: "binding-1", environment: "dev", jobRevision: 1, modelCount: 1 },
	{ id: "binding-2", environment: "test", jobRevision: 2, modelCount: 3 },
].map((task) => ({
	...task,
	deploymentStatus: "ACTIVE",
	desiredDeploymentChecksum: "expected",
	deployedChecksum: "expected",
}));
const preview: ModelRecomputePreview = {
	bindingId: "binding-2",
	environment: "test",
	executionTargetKey: "postgres-primary",
	models: [
		{
			modelSpecId: "chosen",
			name: "本次选中模型",
			status: "INPUTS_MATCH",
			reason: "记录的输入一致",
			lastSucceededAt: "2026-11-23T01:00:00Z",
		},
		{
			modelSpecId: "added",
			name: "另一固定模型",
			status: "RECOMPUTE_NEEDED",
			reason: "输入批次已更新",
			lastSucceededAt: null,
		},
		{
			modelSpecId: "unknown",
			name: "首次运行模型",
			status: "NEEDS_EVIDENCE",
			reason: "缺少运行记录",
			lastSucceededAt: null,
		},
		{
			modelSpecId: "blocked",
			name: "任务版本落后的模型",
			status: "RECOMPUTE_NEEDED",
			readyForRun: false,
			reason: "需同步任务范围",
			lastSucceededAt: null,
		},
	],
};

let root: Root;
let container: HTMLDivElement;

beforeAll(() => {
	vi.stubGlobal("IS_REACT_ACT_ENVIRONMENT", true);
	vi.stubGlobal("matchMedia", (query: string) => ({
		matches: false,
		media: query,
		addListener: () => {},
		removeListener: () => {},
		addEventListener: () => {},
		removeEventListener: () => {},
	}));
});

beforeEach(() => {
	vi.resetAllMocks();
	api.publications.mockResolvedValue([]);
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
});

async function mount(disabled = false) {
	await act(async () =>
		root.render(
			<MemoryRouter>
				<ModelRecomputePreviewAction disabled={disabled} models={selected} />
			</MemoryRouter>,
		),
	);
}

async function chooseTask(bindingId: string) {
	const select = document.querySelector("select")!;
	await act(async () => {
		select.value = bindingId;
		select.dispatchEvent(new Event("change", { bubbles: true }));
	});
}

it("includes fixed views in the task list and keeps them out of the write targets", async () => {
	api.workspace.mockResolvedValue({ bindings: tasks });
	api.preview.mockResolvedValue({
		...preview,
		models: Array.from({ length: 11 }, (_, i) => ({ ...preview.models[0], modelSpecId: `output-${i}` })),
		taskViews: [
			{ modelSpecId: "view-1", name: "biz_dwd_quality_goal_period", requiresDeployment: true },
			{ modelSpecId: "view-2", name: "biz_ads_quality_goal_exception" },
		],
	});
	await mount();
	await act(async () => container.querySelector("button")!.click());
	await chooseTask("binding-2");
	expect(document.body.textContent).toContain("任务范围共 13 个模型");
	await act(async () => document.body.querySelector<HTMLElement>(".ant-pagination-item-2")!.click());
	expect(document.body.textContent).toContain("biz_dwd_quality_goal_period");
	expect(document.body.textContent).toContain("biz_ads_quality_goal_exception");
	expect(document.body.textContent).toContain("任务中的视图版本与当前构建不一致");
});

it("previews the selected task only and exposes states and the existing schedule link", async () => {
	api.workspace.mockResolvedValue({ bindings: tasks });
	api.preview.mockResolvedValue(preview);
	await mount();
	expect(api.workspace).not.toHaveBeenCalled();
	await act(async () => container.querySelector("button")!.click());
	expect(api.workspace).toHaveBeenCalledExactlyOnceWith("plan");
	expect(api.preview).not.toHaveBeenCalled();
	await chooseTask("binding-2");
	expect(api.preview).toHaveBeenCalledExactlyOnceWith("plan", "binding-2");
	expect(document.body.textContent).toContain("与上次成功运行输入一致");
	expect(document.body.textContent).toContain("需要重算");
	expect(document.body.textContent).toContain("待核对运行记录");
	expect(document.body.textContent).toContain("需核对部署");
	expect(document.body.textContent).toContain("其他加工任务的模型");
	expect(document.body.textContent).toContain("本次勾选中需先更新加工任务版本的模型（1）");
	const addToTask = Array.from(document.querySelectorAll("button")).find(
		(button) => button.textContent === "加入加工任务",
	);
	expect(addToTask?.disabled).toBe(true);
	expect(addToTask?.title).toBe("所选模型在该环境还没建好表结构，暂不能加入加工任务");
	expect(document.body.textContent).toContain("postgres-primary");
	expect(document.querySelector("a")?.getAttribute("href")).toBe("/ops/instances?tab=schedule&planId=plan");
});

it("links a stopped replay to its exact instance and reports the existing outcome", async () => {
	api.workspace.mockResolvedValue({ bindings: [{ ...tasks[1], allowedActions: ["RUN_NOW"] }] });
	api.preview.mockResolvedValue(preview);
	api.runReceipt.mockReturnValue({
		bindingId: "binding-2",
		airflowDagId: "dts_plan_exact",
		airflowRunId: "stopped-run",
		status: "CANCELLED",
		replayed: true,
	});
	await mount();
	await act(async () => container.querySelector("button")!.click());
	const configure = [...document.querySelectorAll("button")].find((item) =>
		item.textContent?.includes("配置运行待重算模型"),
	);
	await act(async () => configure?.click());
	const submit = [...document.querySelectorAll("button")].find((item) => item.textContent === "提交计划");
	await act(async () => submit?.click());

	expect(document.body.textContent).toContain("已核对原运行。本次运行已停止");
	expect(document.body.textContent).not.toContain("运行已提交");
	const instance = [...document.querySelectorAll("a")].find((item) => item.textContent === "查看本次实例");
	expect(instance?.getAttribute("href")).toBe("/ops/instances?planId=plan&runId=stopped-run&dagId=dts_plan_exact");
});

it("does not silently use the first plan when the caller supplies models in different plans", async () => {
	await act(async () =>
		root.render(
			<MemoryRouter>
				<ModelRecomputePreviewAction
					disabled={false}
					models={[...selected, { ...selected[0], planId: "another-plan" }]}
				/>
			</MemoryRouter>,
		),
	);
	expect(container.querySelector("button")?.disabled).toBe(true);
	expect(api.workspace).not.toHaveBeenCalled();
});

it("keeps a failed workspace distinct from an empty task list and allows retry", async () => {
	api.workspace.mockRejectedValueOnce(new Error("Unavailable")).mockResolvedValueOnce({ bindings: [] });
	await mount();
	await act(async () => container.querySelector("button")!.click());
	expect(document.body.textContent).toContain("无法读取加工任务");
	expect(document.body.textContent).not.toContain("当前空间暂无已部署的加工任务");
	const retry = Array.from(document.querySelectorAll("button")).find((button) => button.textContent === "重新加载");
	await act(async () => retry!.click());
	expect(document.body.textContent).toContain("当前空间暂无已部署的加工任务");
	expect(api.preview).not.toHaveBeenCalled();
});

it("distinguishes deploying tasks from an empty workspace", async () => {
	api.workspace
		.mockResolvedValueOnce({ bindings: [{ ...tasks[0], deploymentStatus: "DEPLOYING", deployedChecksum: "old" }] })
		.mockResolvedValueOnce({ bindings: [tasks[1]] });
	api.preview.mockResolvedValue(preview);
	await mount();
	await act(async () => container.querySelector("button")!.click());
	expect(document.body.textContent).toContain("当前有加工任务正在部署更新");
	expect(document.body.textContent).not.toContain("当前空间暂无已部署的加工任务");
	const retry = Array.from(document.querySelectorAll("button")).find((button) => button.textContent === "重新加载");
	await act(async () => retry!.click());
	expect(api.preview).toHaveBeenCalledExactlyOnceWith("plan", "binding-2");
});

it("automatically previews a sole task and respects the operator gate", async () => {
	api.workspace.mockResolvedValue({
		bindings: [
			{ ...tasks[0], deployedChecksum: "stale" },
			{ ...tasks[1], airflowPaused: true },
		],
	});
	api.preview.mockResolvedValue(preview);
	await mount(true);
	expect(container.querySelector("button")?.disabled).toBe(true);
	expect(api.workspace).not.toHaveBeenCalled();
	await mount();
	await act(async () => container.querySelector("button")!.click());
	expect(api.preview).toHaveBeenCalledExactlyOnceWith("plan", "binding-2");
});

it("requires explicit task selection within a build environment even for one matching task", async () => {
	api.workspace.mockResolvedValue({ bindings: tasks });
	api.preview.mockResolvedValue(preview);
	await act(async () =>
		root.render(
			<MemoryRouter>
				<ModelRecomputePreviewAction models={selected} disabled={false} environment="test" />
			</MemoryRouter>,
		),
	);
	await act(async () => container.querySelector("button")!.click());
	expect(api.preview).not.toHaveBeenCalled();
	expect([...document.querySelectorAll("select option")].map((item) => item.getAttribute("value"))).toEqual([
		"",
		"binding-2",
	]);
	await chooseTask("binding-2");
	expect(api.preview).toHaveBeenCalledExactlyOnceWith("plan", "binding-2");
	expect(document.body.textContent).toContain("postgres-primary");
});

it("opens the same confirmation for selected models or the entire task's pending models", async () => {
	const expectedBinding = { ...tasks[1], allowedActions: ["RUN_NOW"] };
	api.workspace.mockResolvedValue({ bindings: [expectedBinding] });
	api.preview.mockResolvedValue(preview);
	await mount();
	await act(async () => container.querySelector("button")!.click());
	const button = (text: string) =>
		Array.from(document.querySelectorAll("button")).find((node) => node.textContent === text)!;
	await act(async () => button("配置并运行所选模型（1）").click());
	expect(api.configureRun).toHaveBeenLastCalledWith("binding-2", {
		selectedModelSpecIds: ["chosen"],
		includeDownstream: false,
	});
	await act(async () => button("返回预览").click());
	await act(async () => document.querySelector<HTMLInputElement>('input[type="checkbox"]')!.click());
	await act(async () => button("配置运行待重算模型（1）").click());
	expect(api.configureRun).toHaveBeenLastCalledWith("binding-2", {
		selectedModelSpecIds: ["added"],
		includeDownstream: true,
	});
	await act(async () => button("返回预览").click());
	await act(async () => button("配置初始化未运行模型（1）").click());
	expect(api.configureRun).toHaveBeenLastCalledWith("binding-2", {
		selectedModelSpecIds: ["unknown"],
		includeDownstream: false,
	});
});

it.each([false, true])("requires one target with all 13 selected models (complete target available: %s)", async (hasCompleteTarget) => {
	const tables = Array.from({ length: 11 }, (_, i) => ({ id: `table-${i}`, name: `表${i}` }));
	const views = ["biz_dwd_quality_goal_period", "biz_ads_quality_goal_exception"].map(name => ({ id: name, name }));
	const publication = (executionTargetKey: string, rows: { id: string }[]) => ({
		executionTargetKey, environment: "dev", canDeploy: true, entries: rows.map(({ id }) => ({ modelSpecId: id })),
	});
	api.publications.mockResolvedValue([
		publication("primary", tables), publication("secondary", views),
		...(hasCompleteTarget ? [publication("primary", views)] : []),
	]);
	api.defaultPreview.mockResolvedValue({ models: [], eligibleExistingBindings: [] });
	await act(async () => root.render(
		<ModelTaskSyncAction planId="plan" models={[...tables, ...views]} environment="dev" onSynced={() => {}} />,
	));
	const button = container.querySelector("button")!;
	expect(button.disabled).toBe(!hasCompleteTarget);
	await act(async () => button.click());
	if (hasCompleteTarget) {
		expect(api.defaultPreview).toHaveBeenCalledExactlyOnceWith("plan", { environment: "dev", executionTargetKey: "primary" });
	} else {
		expect(container.textContent).toContain("primary 缺少 biz_dwd_quality_goal_period、biz_ads_quality_goal_exception");
		expect(api.defaultPreview).not.toHaveBeenCalled();
	}
});

it("adds built models to the default task from the empty state and then waits for deployment", async () => {
	api.workspace
		.mockResolvedValueOnce({ bindings: [] })
		.mockResolvedValueOnce({ bindings: [{ ...tasks[1], deploymentStatus: "DEPLOYING", deployedChecksum: "old" }] });
	api.publications.mockResolvedValue([
		{
			candidateId: "candidate-1",
			candidateVersion: 1,
			environment: "test",
			executionTargetKey: "postgres-primary",
			models: [],
			releaseIds: [],
			canDeploy: true,
			entries: selected.map(({ id, name }) => ({ releaseId: `entry-${id}`, modelSpecId: id, modelRevision: 1, name })),
		},
	]);
	api.defaultPreview.mockResolvedValue({
		environment: "test",
		executionTargetKey: "postgres-primary",
		bindingId: null,
		bindingVersion: null,
		scopeChecksum: null,
		models: selected.map(({ id, name }) => ({
			modelSpecId: id,
			name,
			modelRevision: 1,
			implementationRevision: 1,
			targetIdentifier: `dwd.${id}`,
			inCurrentScope: false,
		})),
		eligibleExistingBindings: [],
		previewChecksum: "preview-checksum",
		canSync: true,
	});
	api.syncDefault.mockResolvedValue({
		bindingId: "binding-new",
		jobRevision: 3,
		scopeChecksum: "scope",
		replayed: false,
	});
	await mount();
	await act(async () => container.querySelector("button")!.click());
	expect(document.body.textContent).toContain("所选模型还没加入加工任务");
	const button = (label: string) =>
		Array.from(document.querySelectorAll("button")).find((item) => item.textContent === label);
	await act(async () => button("加入加工任务")!.click());
	expect(api.defaultPreview).toHaveBeenCalledWith("plan", {
		environment: "test",
		executionTargetKey: "postgres-primary",
	});
	expect(document.body.textContent).toContain("本次纳入");
	await act(async () => button("确认同步")!.click());
	expect(api.syncDefault).toHaveBeenCalledExactlyOnceWith("plan", {
		environment: "test",
		executionTargetKey: "postgres-primary",
		previewChecksum: "preview-checksum",
		deploymentId: expect.any(String),
	});
	expect(document.body.textContent).toContain("已加入默认加工任务 r3，正在部署");
	expect(document.body.textContent).toContain("当前有加工任务正在部署更新");
	expect(api.workspace).toHaveBeenCalledTimes(2);
});

it("filters ODS source and schema-only models out of recompute preview outside-task warnings and sync", async () => {
	const odsSource = { id: "ods-src", planId: "plan", name: "ODS原始表", modelType: "SOURCE", layer: "ODS" } as ModelSpecView;
	const schemaOnly = {
		id: "schema-only",
		planId: "plan",
		name: "仅建表结构模型",
		modelType: "FACT",
		layer: "DWD",
		materialization: "table",
		generationStrategy: null,
		implementationSchemaOnly: true,
	} as ModelSpecView;
	const chosen = selected[0];
	const outside = selected[1];

	// Only schema-only selection disables the preview button directly.
	await act(async () =>
		root.render(
			<MemoryRouter>
				<ModelRecomputePreviewAction disabled={false} models={[schemaOnly]} />
			</MemoryRouter>,
		),
	);
	expect(container.querySelector("button")?.disabled).toBe(true);
	expect(container.querySelector("button")?.title).toContain("没有可加入加工任务");

	// Selecting an in-task model plus ODS source & schema-only produces no false outside-task alert.
	api.workspace.mockResolvedValue({ bindings: [tasks[1]] });
	api.preview.mockResolvedValue(preview);
	await act(async () =>
		root.render(
			<MemoryRouter>
				<ModelRecomputePreviewAction disabled={false} models={[chosen, odsSource, schemaOnly]} />
			</MemoryRouter>,
		),
	);
	await act(async () => container.querySelector("button")!.click());
	expect(document.body.textContent).not.toContain("本次勾选中不在该任务范围的模型");

	// Selecting an outside business model plus ODS source & schema-only keeps 加入加工任务 enabled for the business models only.
	await act(async () => root.unmount());
	root = createRoot(container);
	api.publications.mockResolvedValue([
		{
			environment: "test",
			executionTargetKey: "postgres-primary",
			canDeploy: true,
			entries: [chosen, outside].map(({ id, name }) => ({ releaseId: `r-${id}`, modelSpecId: id, modelRevision: 1, name })),
		},
	]);
	await act(async () =>
		root.render(
			<MemoryRouter>
				<ModelRecomputePreviewAction disabled={false} models={[chosen, outside, odsSource, schemaOnly]} />
			</MemoryRouter>,
		),
	);
	await act(async () => container.querySelector("button")!.click());
	expect(document.body.textContent).toContain("本次勾选中不在该任务范围的模型（1）");
	expect(document.body.textContent).not.toContain("ODS原始表");
	expect(document.body.textContent).not.toContain("仅建表结构模型");
	const addButton = Array.from(document.querySelectorAll("button")).find((item) => item.textContent === "加入加工任务");
	expect(addButton?.disabled).toBe(false);
});

it("sorts, labels, and auto-selects the sole default task ahead of non-default tasks", async () => {
	const nonDefault = {
		...tasks[0],
		id: "a695b9a4-0000-0000-0000-0000465e7f19",
		environment: "dev",
		modelCount: 11,
		defaultBinding: false,
		airflowPaused: true,
	};
	const defaultTask = {
		...tasks[0],
		id: "b2d54c8f-0000-0000-0000-0000481fde5b",
		environment: "dev",
		modelCount: 13,
		defaultBinding: true,
		airflowPaused: false,
	};
	api.workspace.mockResolvedValue({ bindings: [nonDefault, defaultTask] });
	api.preview.mockResolvedValue({ ...preview, bindingId: defaultTask.id, environment: "dev" });
	await mount();
	await act(async () => container.querySelector("button")!.click());

	const options = [...document.querySelectorAll("select option")];
	expect(options.map((item) => item.getAttribute("value"))).toEqual(["", defaultTask.id, nonDefault.id]);
	expect(options[1].textContent).toContain("默认加工任务");
	expect(options[1].textContent).toContain("481fde5b");
	expect(options[2].textContent).not.toContain("默认加工任务");
	expect(options[2].textContent).toContain("465e7f19（已暂停）");
	expect(document.querySelector("select")?.value).toBe(defaultTask.id);
	expect(api.preview).toHaveBeenCalledExactlyOnceWith("plan", defaultTask.id);
});

it("requires explicit selection when multiple environments each have a default task", async () => {
	const devDefault = { ...tasks[0], id: "dev-default", environment: "dev", defaultBinding: true };
	const testDefault = { ...tasks[1], id: "test-default", environment: "test", defaultBinding: true };
	const devLegacy = { ...tasks[0], id: "dev-legacy", environment: "dev", defaultBinding: false };
	api.workspace.mockResolvedValue({ bindings: [devLegacy, devDefault, testDefault] });
	api.preview.mockResolvedValue(preview);
	await mount();
	await act(async () => container.querySelector("button")!.click());

	expect([...document.querySelectorAll("select option")].map((item) => item.getAttribute("value"))).toEqual([
		"",
		"dev-default",
		"test-default",
		"dev-legacy",
	]);
	expect(document.querySelector("select")?.value).toBe("");
	expect(api.preview).not.toHaveBeenCalled();
});
