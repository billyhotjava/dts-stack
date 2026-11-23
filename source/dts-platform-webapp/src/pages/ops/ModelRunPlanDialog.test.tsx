// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";
import type { ModelRunInput, ModelRunOptions, ModelRunRequest, ModelRunSelection } from "@/api/modelRunPlanApi";

const api = vi.hoisted(() => ({
	options: vi.fn(),
	snapshot: vi.fn(),
	create: vi.fn(),
	run: vi.fn(),
	policy: vi.fn(),
}));
vi.mock("@/api/modelRunPlanApi", () => ({
	getModelRunOptions: api.options,
	getModelRunTableSnapshot: api.snapshot,
	createModelRunPlan: api.create,
	saveModelRunPolicy: api.policy,
}));
vi.mock("@/api/modelSpecApi", () => ({ runPlanExecutionNow: api.run }));

import { ModelRunPlanDialog } from "./ModelRunPlanDialog";

let root: Root;
let container: HTMLDivElement;
let submitted: ReturnType<typeof vi.fn>;

const options = {
	bindingVersion: 3,
	sources: [],
	models: [],
	executorLimits: { timeoutSeconds: 300, threads: 4 },
} satisfies ModelRunOptions;
const budgetSource = {
	sourceBindingId: "budget-source",
	resolvedVersion: "v1",
	reference: "public.ods_finance_budget",
};
const budgetBatchLabel = `${budgetSource.reference} 已提交批次`;
const olderBatch: ModelRunInput = {
	sourceBindingId: budgetSource.sourceBindingId,
	resolvedVersion: budgetSource.resolvedVersion,
	taskId: 42,
	executionId: 103,
	batchId: "budget-batch-old",
	committedRows: 8,
	schemaName: "public",
	tableName: "ods_finance_budget",
	dataSourceId: "warehouse",
	committedAt: "2026-11-22T00:00:00Z",
	coverageStatus: "UNSPECIFIED",
};
const newestBatch: ModelRunInput = {
	...olderBatch,
	taskId: 45,
	executionId: 105,
	batchId: "budget-batch-new",
	committedRows: 10,
	committedAt: "2026-11-23T00:00:00Z",
};
const selected = { selectedModelSpecIds: ["model-1"], includeDownstream: true } satisfies ModelRunSelection;
const effectiveModels = [
	{ modelSpecId: "model-1", name: "预算明细" },
	{ modelSpecId: "model-2", name: "预算下游汇总" },
];

beforeAll(() => {
	Object.defineProperty(window, "matchMedia", {
		writable: true,
		value: (query: string) => ({
			matches: false,
			media: query,
			addListener: () => {},
			removeListener: () => {},
			addEventListener: () => {},
			removeEventListener: () => {},
			dispatchEvent: () => false,
		}),
	});
});
beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
	submitted = vi.fn();
	api.options.mockResolvedValue(options);
	api.create.mockImplementation(async (_plan, _binding, _operation, request) => plan(request));
	api.run.mockResolvedValue({
		pipelineRunGroupId: "group-1",
		airflowDagId: "managed_dag",
		airflowRunId: "managed_run",
		status: "SUBMITTED",
	});
});
afterEach(() => {
	act(() => root.unmount());
	container.remove();
	vi.clearAllMocks();
});

function plan(request: Partial<ModelRunRequest> = {}, expiresAt = new Date(Date.now() + 300000).toISOString()) {
	return {
		id: "bounded-plan",
		checksum: "a".repeat(64),
		expiresAt,
		bindingVersion: 3,
		request,
		inputs: [],
		upstreams: [],
		target: { database: "warehouse", schema: "dwd" },
		estimates: [{ kind: "MODEL", objectId: "model-1", totalCost: 5, outputRows: 1 }],
	};
}

const button = (text: string) =>
	[...document.body.querySelectorAll("button")].find(
		(value) => value.textContent?.replace(/\s/g, "") === text,
	) as HTMLButtonElement;
const checkbox = () => document.body.querySelector<HTMLInputElement>('input[type="checkbox"]');
const displayedChoice = (label: string) =>
	document.body.querySelector(`input[aria-label="${label}"]`)?.closest(".ant-select")?.textContent;
async function dropdown(label: string) {
	const selector = document.body.querySelector(`input[aria-label="${label}"]`)?.closest(".ant-select-selector");
	expect(selector).not.toBeNull();
	await act(async () => selector?.dispatchEvent(new MouseEvent("mousedown", { bubbles: true })));
	return [
		...document.body.querySelectorAll<HTMLElement>(
			".ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option",
		),
	];
}
async function choose(label: string, search: string) {
	const choice = (await dropdown(label)).find((option) => option.textContent?.includes(search));
	expect(choice).toBeDefined();
	await act(async () => choice?.click());
}
async function mount(extra: Partial<React.ComponentProps<typeof ModelRunPlanDialog>> = {}) {
	await act(async () =>
		root.render(
			<ModelRunPlanDialog
				planId="warehouse-plan"
				planName="付款模型"
				bindingId="job-1"
				onClose={() => {}}
				onSubmitted={submitted}
				{...extra}
			/>,
		),
	);
}

it("shows the two operational modes and requires a plan and confirmation before full recomputation", async () => {
	await mount();
	expect((await dropdown("运行方式")).map((option) => option.textContent)).toEqual(["增量运行", "全量重算"]);
	await act(async () =>
		document.body
			.querySelector<HTMLElement>('input[aria-label="运行方式"]')
			?.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape", bubbles: true })),
	);
	expect(button("提交全量重算").disabled).toBe(true);
	expect(api.run).not.toHaveBeenCalled();
	await act(async () => button("估算运行成本").click());
	expect(api.create).toHaveBeenCalledWith(
		"warehouse-plan",
		"job-1",
		expect.any(String),
		expect.objectContaining({ mode: "INITIALIZE", sources: [], outputRange: null }),
	);
	expect(button("提交全量重算").disabled).toBe(true);
	await act(async () => checkbox()?.click());
	await act(async () => button("提交全量重算").click());
	expect(api.run).toHaveBeenCalledWith("warehouse-plan", "job-1", expect.any(String), {
		runPlanId: "bounded-plan",
		checksum: "a".repeat(64),
	});
	expect(submitted).toHaveBeenCalledWith(expect.objectContaining({ airflowRunId: "managed_run" }));
});

it.each(["INITIALIZE", "INCREMENTAL"] as const)("defaults to the newest committed batch in %s", async (initialMode) => {
	api.options.mockResolvedValue({ ...options, sources: [{ ...budgetSource, batches: [newestBatch, olderBatch] }] });
	await mount({ initialMode });
	expect(displayedChoice(budgetBatchLabel)).toContain("最新");
	expect(displayedChoice(budgetBatchLabel)).toContain("10 行");
	expect(displayedChoice(budgetBatchLabel)).not.toContain("budget-batch-new");
	expect(document.body.querySelector('input[aria-label*="接入任务编号"]')).toBeNull();
	if (initialMode === "INCREMENTAL") await act(async () => checkbox()?.click());
	await act(async () => button("估算运行成本").click());
	expect(api.create.mock.calls[0][3]).toMatchObject({
		mode: initialMode,
		sources: [
			{
				sourceBindingId: budgetSource.sourceBindingId,
				resolvedVersion: budgetSource.resolvedVersion,
				ingestionTaskId: newestBatch.taskId,
				executionId: newestBatch.executionId,
				batchId: newestBatch.batchId,
				range: null,
			},
		],
	});
	expect(api.create.mock.calls[0][3]).not.toHaveProperty("initializeFromSelectedBatches");
});

it("keeps a manually chosen successful batch when switching modes and invalidates the earlier plan", async () => {
	api.options.mockResolvedValue({ ...options, sources: [{ ...budgetSource, batches: [newestBatch, olderBatch] }] });
	await mount({ onPolicySaved: () => {} });
	await act(async () => button("估算运行成本").click());
	await act(async () => checkbox()?.click());
	expect(button("提交全量重算").disabled).toBe(false);
	await choose(budgetBatchLabel, "budget-batch-old");
	expect(button("提交全量重算").disabled).toBe(true);
	await choose("运行方式", "增量运行");
	expect(displayedChoice(budgetBatchLabel)).toContain("8 行");
	expect(displayedChoice(budgetBatchLabel)).not.toContain("最新");
	expect(button("估算运行成本").disabled).toBe(true);
	await act(async () => checkbox()?.click());
	await act(async () => button("估算运行成本").click());
	expect(api.create.mock.calls[1][3]).toMatchObject({
		mode: "INCREMENTAL",
		sources: [{ ingestionTaskId: olderBatch.taskId, executionId: olderBatch.executionId, batchId: olderBatch.batchId }],
	});
	expect(button("保存为定时运行配置").title).toContain("所选接入任务的最新成功批次");
});

it("requires an explicit complete-file choice and keeps full-replacement confirmation", async () => {
	api.options.mockResolvedValue({ ...options, sources: [{ ...budgetSource, batches: [newestBatch, olderBatch] }] });
	await mount();
	await act(async () => button("估算运行成本").click());
	expect(api.create.mock.calls[0][3]).not.toHaveProperty("initializeFromSelectedBatches");
	const snapshot = document.body.querySelector<HTMLInputElement>('input[type="radio"][value="selected"]');
	await act(async () => snapshot?.click());
	expect(button("提交全量重算").disabled).toBe(true);
	expect(document.body.textContent).toContain("旧批次仍保留在 ODS");
	api.create.mockResolvedValueOnce(plan({ mode: "INITIALIZE" }));
	await act(async () => button("估算运行成本").click());
	expect(api.create.mock.calls[1][3]).toMatchObject({ mode: "INITIALIZE", initializeFromSelectedBatches: true });
	expect(document.body.textContent).toContain("运行计划未确认所选的全量输入方式");
	expect(button("提交全量重算").disabled).toBe(true);
	await act(async () => button("估算运行成本").click());
	expect(button("提交全量重算").disabled).toBe(true);
	expect(api.run).not.toHaveBeenCalled();
	await act(async () => checkbox()?.click());
	await act(async () => button("提交全量重算").click());
	expect(submitted).toHaveBeenCalledTimes(1);
});

it("blocks estimation when a source has no successful batch", async () => {
	api.options.mockResolvedValue({ ...options, sources: [{ ...budgetSource, batches: [] }] });
	await mount();
	expect(document.body.textContent).toContain("还有 1 个来源暂无可选的成功批次");
	expect(button("估算运行成本").disabled).toBe(true);
	expect(api.create).not.toHaveBeenCalled();
});

it("retries an ambiguous submit with the same identity rather than opening another run", async () => {
	await mount();
	await act(async () => button("估算运行成本").click());
	await act(async () => checkbox()?.click());
	api.run.mockRejectedValueOnce(new Error("连接中断"));
	await act(async () => button("提交全量重算").click());
	expect(submitted).not.toHaveBeenCalled();
	await act(async () => button("提交全量重算").click());
	expect(api.run.mock.calls[0]).toEqual(api.run.mock.calls[1]);
	expect(submitted).toHaveBeenCalledTimes(1);
});

it("keeps an expired plan visible and refuses to submit it", async () => {
	await mount();
	api.create.mockResolvedValueOnce(plan({}, new Date(Date.now() - 1000).toISOString()));
	await act(async () => button("估算运行成本").click());
	expect(button("提交全量重算").disabled).toBe(true);
	expect(api.run).not.toHaveBeenCalled();
	expect(document.body.textContent).toContain("运行计划已过期");
});

it("previews and submits exactly the approved model range without enabling periodic policy", async () => {
	api.options.mockResolvedValue({ ...options, models: effectiveModels });
	api.create.mockResolvedValueOnce(plan({ selectedModelSpecIds: ["model-2", "model-1"] }));
	await mount({ selection: selected, onPolicySaved: api.policy });
	expect(api.options).toHaveBeenCalledExactlyOnceWith("warehouse-plan", "job-1", selected);
	expect(document.body.textContent).toContain("本次运行模型（2） · 含任务内下游");
	expect(document.body.textContent).toContain("预算下游汇总");
	await act(async () => button("估算运行成本").click());
	expect(api.create.mock.calls[0][3]).toMatchObject(selected);
	await act(async () => checkbox()?.click());
	await act(async () => button("提交全量重算").click());
	expect(api.run).toHaveBeenCalledTimes(1);
	await choose("运行方式", "增量运行");
	expect(button("保存为定时运行配置")).toBeUndefined();
	expect(api.policy).not.toHaveBeenCalled();
});

it("refuses to submit a plan when the server freezes a different model range", async () => {
	api.options.mockResolvedValue({ ...options, models: effectiveModels });
	api.create.mockResolvedValueOnce(plan({ selectedModelSpecIds: ["model-1", "other-model"] }));
	await mount({ selection: selected });
	await act(async () => button("估算运行成本").click());
	expect(document.body.textContent).toContain("可运行的模型范围已变化");
	expect(button("提交全量重算").disabled).toBe(true);
	expect(api.run).not.toHaveBeenCalled();
});

it("blocks cost estimation when an included downstream model needs a task version update", async () => {
	api.options.mockResolvedValue({ ...options, models: effectiveModels });
	await mount({ selection: selected, unavailableModelIds: ["model-2"] });
	expect(document.body.textContent).toContain("本次范围包含版本尚未同步的模型");
	expect(document.body.textContent).toContain("预算下游汇总");
	expect(button("估算运行成本").disabled).toBe(true);
	expect(api.create).not.toHaveBeenCalled();
});

it("loads and submits verified physical table snapshots for multi-writer or batchless ODS sources", async () => {
	api.options.mockResolvedValue({ ...options, sources: [{ ...budgetSource, batches: [] }] });
	api.snapshot.mockResolvedValue({
		sourceBindingId: budgetSource.sourceBindingId,
		resolvedVersion: budgetSource.resolvedVersion,
		taskId: 0,
		executionId: 0,
		batchId: `table-snapshot:v1:${"a".repeat(32)}`,
		committedRows: 120,
		schemaName: "public",
		tableName: "ods_finance_budget",
		dataSourceId: "warehouse",
		committedAt: "2026-11-23T05:00:00Z",
		coverageStatus: "UNSPECIFIED",
		objectId: 901,
		inputScope: "TABLE_SNAPSHOT",
		columnDigest: "b".repeat(32),
	});
	await mount();
	expect(button("估算运行成本").disabled).toBe(true);
	const tableRadio = document.body.querySelector<HTMLInputElement>('input[type="radio"][value="table_snapshot"]');
	await act(async () => tableRadio?.click());
	expect(api.snapshot).toHaveBeenCalledExactlyOnceWith("warehouse-plan", "job-1", budgetSource.sourceBindingId, undefined);
	expect(document.body.textContent).toContain("全表快照 · 120 行");
	expect(button("估算运行成本").disabled).toBe(false);
	await act(async () => button("估算运行成本").click());
	expect(api.create.mock.calls[0][3]).toMatchObject({
		mode: "INITIALIZE",
		sources: [
			{
				sourceBindingId: budgetSource.sourceBindingId,
				resolvedVersion: budgetSource.resolvedVersion,
				ingestionTaskId: 0,
				executionId: 0,
				batchId: `table-snapshot:v1:${"a".repeat(32)}`,
				range: null,
				inputScope: "TABLE_SNAPSHOT",
				objectId: 901,
				columnDigest: "b".repeat(32),
			},
		],
	});
	expect(api.create.mock.calls[0][3]).not.toHaveProperty("initializeFromSelectedBatches");
	await act(async () => checkbox()?.click());
	await act(async () => button("提交全量重算").click());
	expect(submitted).toHaveBeenCalledTimes(1);
});
