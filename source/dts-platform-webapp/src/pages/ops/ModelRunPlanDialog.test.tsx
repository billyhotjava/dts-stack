// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";
import type { ModelRunSelection } from "@/api/modelRunPlanApi";

const api = vi.hoisted(() => ({ options: vi.fn(), batch: vi.fn(), create: vi.fn(), run: vi.fn(), policy: vi.fn() }));
vi.mock("@/api/modelRunPlanApi", () => ({
	getModelRunOptions: api.options,
	getModelRunCommittedBatch: api.batch,
	createModelRunPlan: api.create,
	saveModelRunPolicy: api.policy,
}));
vi.mock("@/api/modelSpecApi", () => ({ runPlanExecutionNow: api.run }));

import { ModelRunPlanDialog } from "./ModelRunPlanDialog";

let root: Root;
let container: HTMLDivElement;
let submitted: ReturnType<typeof vi.fn>;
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
	api.options.mockResolvedValue({
		bindingVersion: 3,
		sources: [],
		executorLimits: { timeoutSeconds: 300, threads: 4 },
	});
	api.create.mockImplementation(async () => plan());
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
function plan(expiresAt = new Date(Date.now() + 300000).toISOString()) {
	return {
		id: "bounded-plan",
		checksum: "a".repeat(64),
		expiresAt,
		bindingVersion: 3,
		inputs: [],
		upstreams: [],
		target: { database: "warehouse", schema: "dwd" },
		estimates: [{ kind: "MODEL", objectId: "model-1", totalCost: 5, outputRows: 1 }],
	};
}
const button = (text: string) =>
	Array.from(document.body.querySelectorAll("button")).find(
		(value) => value.textContent?.replace(/\s/g, "") === text,
	) as HTMLButtonElement;
async function input(label: string, value: string) {
	const element = document.body.querySelector(`input[aria-label="${label}"]`) as HTMLInputElement;
	await act(async () => {
		Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set?.call(element, value);
		element.dispatchEvent(new Event("input", { bubbles: true }));
		element.dispatchEvent(new Event("change", { bubbles: true }));
	});
}
async function mount() {
	await act(async () =>
		root.render(
			<ModelRunPlanDialog
				planId="warehouse-plan"
				planName="付款模型"
				bindingId="job-1"
				onClose={() => {}}
				onSubmitted={submitted}
				onPolicySaved={() => {}}
			/>,
		),
	);
	await input("日期字段", "event_date");
	await input("开始日期（含）", "2026-11-01");
	await input("结束日期（不含）", "2026-12-01");
}
it("requires a server-generated plan before any computation can be submitted", async () => {
	await mount();
	expect(button("提交只读试算").disabled).toBe(true);
	expect(api.run).not.toHaveBeenCalled();
	await act(async () => button("估算运行成本").click());
	expect(api.create).toHaveBeenCalledWith(
		"warehouse-plan",
		"job-1",
		expect.any(String),
		expect.objectContaining({
			mode: "TRIAL",
			sources: [],
			outputRange: { field: "event_date", fromInclusive: "2026-11-01", toExclusive: "2026-12-01" },
		}),
	);
	expect(api.run).not.toHaveBeenCalled();
	await act(async () => button("提交只读试算").click());
	expect(api.run).toHaveBeenCalledWith("warehouse-plan", "job-1", expect.any(String), {
		runPlanId: "bounded-plan",
		checksum: "a".repeat(64),
	});
	expect(submitted).toHaveBeenCalledWith(expect.objectContaining({ airflowRunId: "managed_run" }));
});
it("invalidates an approved plan when its date range changes", async () => {
	await mount();
	await act(async () => button("估算运行成本").click());
	expect(button("提交只读试算").disabled).toBe(false);
	await input("结束日期（不含）", "2027-01-01");
	expect(button("提交只读试算").disabled).toBe(true);
	expect(api.run).not.toHaveBeenCalled();
});
it("clears trial dates when entering full initialization", async () => {
	await mount();
	const selector = document.body.querySelector('input[aria-label="运行方式"]')?.closest(".ant-select-selector");
	expect(selector).not.toBeNull();
	await act(async () => selector?.dispatchEvent(new MouseEvent("mousedown", { bubbles: true })));
	const initialize = [...document.body.querySelectorAll<HTMLElement>(".ant-select-item-option")].find(
		(option) => option.textContent === "全量重算",
	);
	expect(initialize).toBeDefined();
	await act(async () => initialize?.click());
	expect(document.body.querySelector('input[aria-label="日期字段"]')).toBeNull();
	await act(async () => button("估算运行成本").click());
	expect(api.create).toHaveBeenLastCalledWith(
		"warehouse-plan",
		"job-1",
		expect.any(String),
		expect.objectContaining({ mode: "INITIALIZE", outputRange: null }),
	);
	expect(button("提交全量重算").disabled).toBe(true);
});
it("guides recomputation through required batches, estimate and explicit confirmation", async () => {
	const source = { sourceBindingId: "budget-source", resolvedVersion: "v1", reference: "public.ods_finance_budget" };
	api.options.mockResolvedValue({
		bindingVersion: 3,
		sources: [source],
		executorLimits: { timeoutSeconds: 300, threads: 4 },
	});
	api.batch.mockResolvedValue({ taskId: 42, executionId: 105, batchId: "budget-batch", committedRows: 10 });
	await act(async () =>
		root.render(
			<ModelRunPlanDialog
				planId="warehouse-plan"
				planName="财务部"
				bindingId="job-1"
				initialMode="INITIALIZE"
				onClose={() => {}}
				onSubmitted={submitted}
			/>,
		),
	);
	expect(document.body.querySelector('input[aria-label="日期字段"]')).toBeNull();
	expect(document.body.textContent).toContain("还有 1 个来源需要填写接入任务编号并读取批次");
	expect(button("估算运行成本").disabled).toBe(true);
	expect(button("提交全量重算").disabled).toBe(true);
	await input(`${source.reference} 接入任务编号`, "42");
	await act(async () => button("读取已提交批次").click());
	expect(api.batch).toHaveBeenCalledExactlyOnceWith("warehouse-plan", "job-1", source.sourceBindingId, 42, undefined);
	expect(document.body.textContent).toContain("请先估算运行成本");
	expect(button("估算运行成本").disabled).toBe(false);
	await act(async () => button("估算运行成本").click());
	expect(api.create).toHaveBeenCalledWith(
		"warehouse-plan",
		"job-1",
		expect.any(String),
		expect.objectContaining({
			mode: "INITIALIZE",
			outputRange: null,
			sources: [
				{
					sourceBindingId: source.sourceBindingId,
					resolvedVersion: source.resolvedVersion,
					ingestionTaskId: 42,
					executionId: 105,
					batchId: "budget-batch",
					range: null,
				},
			],
		}),
	);
	expect(document.body.textContent).toContain("请先确认重算范围和输入覆盖");
	expect(button("提交全量重算").disabled).toBe(true);
	expect(api.run).not.toHaveBeenCalled();
	await act(async () => document.body.querySelector<HTMLInputElement>('input[type="checkbox"]')?.click());
	expect(button("提交全量重算").disabled).toBe(false);
	await act(async () => button("提交全量重算").click());
	expect(submitted).toHaveBeenCalledWith(expect.objectContaining({ airflowRunId: "managed_run" }));
});
it("retries an ambiguous submit with the same identity rather than opening another run", async () => {
	await mount();
	await act(async () => button("估算运行成本").click());
	api.run.mockRejectedValueOnce(new Error("连接中断"));
	await act(async () => button("提交只读试算").click());
	expect(submitted).not.toHaveBeenCalled();
	await act(async () => button("提交只读试算").click());
	expect(api.run.mock.calls[0]).toEqual(api.run.mock.calls[1]);
	expect(submitted).toHaveBeenCalledTimes(1);
});
it("keeps an expired plan visible and refuses to submit it", async () => {
	await mount();
	api.create.mockResolvedValueOnce(plan(new Date(Date.now() - 1000).toISOString()));
	await act(async () => button("估算运行成本").click());
	expect(button("提交只读试算").disabled).toBe(true);
	expect(api.run).not.toHaveBeenCalled();
	expect(document.body.textContent).toContain("运行计划已过期");
});

const selected = { selectedModelSpecIds: ["model-1"], includeDownstream: true } satisfies ModelRunSelection;
const effectiveModels = [
	{ modelSpecId: "model-1", name: "预算明细" },
	{ modelSpecId: "model-2", name: "预算下游汇总" },
];

async function mountScoped(unavailableModelIds?: string[]) {
	api.options.mockResolvedValue({
		bindingVersion: 3,
		sources: [],
		models: effectiveModels,
		executorLimits: { timeoutSeconds: 300, threads: 4 },
	});
	await act(async () =>
		root.render(
			<ModelRunPlanDialog
				planId="warehouse-plan"
				planName="付款模型"
				bindingId="job-1"
				selection={selected}
				unavailableModelIds={unavailableModelIds}
				onClose={() => {}}
				onSubmitted={submitted}
				onPolicySaved={api.policy}
			/>,
		),
	);
	await input("日期字段", "event_date");
	await input("开始日期（含）", "2026-11-01");
	await input("结束日期（不含）", "2026-12-01");
}

it("previews and submits a signed selected-model plan without changing periodic policy", async () => {
	api.create.mockResolvedValueOnce({ ...plan(), request: { selectedModelSpecIds: ["model-2", "model-1"] } });
	await mountScoped();
	expect(api.options).toHaveBeenCalledExactlyOnceWith("warehouse-plan", "job-1", selected);
	expect(document.body.textContent).toContain("本次运行模型（2） · 含任务内下游");
	expect(document.body.textContent).toContain("预算下游汇总");
	expect(api.run).not.toHaveBeenCalled();
	await act(async () => button("估算运行成本").click());
	expect(api.create).toHaveBeenCalledWith(
		"warehouse-plan",
		"job-1",
		expect.any(String),
		expect.objectContaining(selected),
	);
	await act(async () => button("提交只读试算").click());
	expect(api.run).toHaveBeenCalledExactlyOnceWith("warehouse-plan", "job-1", expect.any(String), {
		runPlanId: "bounded-plan",
		checksum: "a".repeat(64),
	});
	const selector = document.body.querySelector('input[aria-label="运行方式"]')?.closest(".ant-select-selector");
	await act(async () => selector?.dispatchEvent(new MouseEvent("mousedown", { bubbles: true })));
	const incremental = [...document.body.querySelectorAll<HTMLElement>(".ant-select-item-option")].find(
		(option) => option.textContent === "增量运行",
	);
	await act(async () => incremental?.click());
	expect(button("保存为定时运行配置")).toBeUndefined();
	expect(api.policy).not.toHaveBeenCalled();
});

it("refuses to submit a plan when the server freezes a different model range", async () => {
	api.create.mockResolvedValueOnce({ ...plan(), request: { selectedModelSpecIds: ["model-1", "other-model"] } });
	await mountScoped();
	await act(async () => button("估算运行成本").click());
	expect(document.body.textContent).toContain("可运行的模型范围已变化");
	expect(button("提交只读试算").disabled).toBe(true);
	expect(api.run).not.toHaveBeenCalled();
});

it("blocks cost estimation when an included downstream model needs a task version update", async () => {
	await mountScoped(["model-2"]);
	expect(document.body.textContent).toContain("本次范围包含版本尚未同步的模型");
	expect(document.body.textContent).toContain("预算下游汇总");
	expect(button("估算运行成本").disabled).toBe(true);
	expect(api.create).not.toHaveBeenCalled();
});
