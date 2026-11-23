// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";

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
		(option) => option.textContent === "初始化全量数据",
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
	expect(button("提交数据运行").disabled).toBe(true);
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
