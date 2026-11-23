// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";
import type { PlanExecutionBinding } from "@/api/modelSpecApi";

const api = vi.hoisted(() => ({
	listWarehousePlans: vi.fn(),
	getPlanExecutionWorkspace: vi.fn(),
	runPlanExecutionNow: vi.fn(),
	repairPlanExecutionBinding: vi.fn(),
	listPlanExecutionPublications: vi.fn(),
	enablePlanExecution: vi.fn(),
	deployPlanExecution: vi.fn(),
}));

vi.mock("@/api/warehousePlanApi", () => ({ listWarehousePlans: api.listWarehousePlans }));
vi.mock("@/api/modelSpecApi", () => ({
	getPlanExecutionWorkspace: api.getPlanExecutionWorkspace,
	runPlanExecutionNow: api.runPlanExecutionNow,
	repairPlanExecutionBinding: api.repairPlanExecutionBinding,
	listPlanExecutionPublications: api.listPlanExecutionPublications,
	enablePlanExecution: api.enablePlanExecution,
	deployPlanExecution: api.deployPlanExecution,
}));
vi.mock("./ModelRunPlanDialog", () => ({
	ModelRunPlanDialog: ({ onSubmitted }: { onSubmitted: (value: unknown) => void }) => (
		<button
			type="button"
			onClick={() =>
				onSubmitted({
					pipelineRunGroupId: "group-one",
					bindingId: "binding-a",
					bindingVersion: 4,
					triggerType: "MANUAL",
					airflowDagId: "dts_plan_finance",
					airflowRunId: "manual__finance_one",
					status: "SUBMITTED",
					replayed: false,
				})
			}
		>
			提交已确认计划
		</button>
	),
}));

import { PlanExecutionSchedulePanel } from "./PlanExecutionSchedulePanel";

beforeAll(() => {
	if (!window.matchMedia) {
		Object.defineProperty(window, "matchMedia", {
			writable: true,
			value: (query: string) => ({
				matches: false,
				media: query,
				onchange: null,
				addListener: () => {},
				removeListener: () => {},
				addEventListener: () => {},
				removeEventListener: () => {},
				dispatchEvent: () => false,
			}),
		});
	}
});

let root: Root;
let container: HTMLDivElement;

const plan = (id: string, name: string) => ({ id, name, code: id, tenantId: "t", ownerId: "o" });
const binding = (
	id: string,
	allowedActions: PlanExecutionBinding["allowedActions"],
	extra: Partial<PlanExecutionBinding> = {},
) =>
	({
		id,
		version: 4,
		environment: "prod",
		state: "ONLINE",
		scheduleMode: "MANUAL_ONLY",
		deploymentStatus: "ACTIVE",
		desiredDeploymentChecksum: "c",
		airflowDagId: `dag_${id}`,
		airflowState: "OBSERVED",
		latestOperationalRun: {},
		latestRelation: {},
		allowedActions,
		...extra,
	}) as PlanExecutionBinding;

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
	api.listWarehousePlans.mockResolvedValue([plan("plan-a", "财务规划"), plan("plan-b", "项目规划")]);
	api.getPlanExecutionWorkspace.mockImplementation(async (planId: string) => ({
		planId,
		state: "READY",
		bindings:
			planId === "plan-a"
				? [binding("binding-a", ["RUN_NOW"])]
				: [
						binding("binding-b", ["REPAIR_DEPLOYMENT"], {
							state: "DEGRADED",
							primaryBlocker: { code: "DAG_MISSING", message: "DAG 未注册" } as never,
						}),
					],
	}));
	api.listPlanExecutionPublications.mockResolvedValue([]);
	api.enablePlanExecution.mockResolvedValue({});
	api.runPlanExecutionNow.mockResolvedValue({});
	api.repairPlanExecutionBinding.mockResolvedValue({});
});

afterEach(() => {
	act(() => root.unmount());
	container.remove();
	vi.clearAllMocks();
});

async function mount(focusPlanId?: string) {
	await act(async () => root.render(<PlanExecutionSchedulePanel focusPlanId={focusPlanId} />));
	await act(async () => Promise.resolve());
}

const rows = () =>
	Array.from(container.querySelectorAll("tbody tr")).filter((row) => row.textContent?.includes("规划"));
const buttonIn = (row: Element | undefined, label: string) =>
	Array.from(row?.querySelectorAll("button") ?? []).find((item) => item.textContent?.replace(/\s/g, "") === label);

it("lists each plan's bindings with its state and puts the focused plan first", async () => {
	await mount("plan-b");

	expect(rows().map((row) => row.textContent?.includes("项目规划"))).toEqual([true, false]);
	expect(rows()[0].textContent).toContain("异常");
	expect(rows()[0].textContent).toContain("DAG 未注册");
	expect(rows()[1].textContent).toContain("仅手动运行");
});

it("explains why an incomplete source batch stopped full recomputation", async () => {
	api.listWarehousePlans.mockResolvedValue([plan("plan-a", "财务规划")]);
	api.getPlanExecutionWorkspace.mockResolvedValue({
		planId: "plan-a",
		state: "READY",
		bindings: [
			binding("binding-a", ["RUN_NOW"], {
				latestOperationalRun: { status: "FAILED", errorCode: "MODEL_RUN_INITIALIZE_INPUT_INCOMPLETE" },
			}),
		],
	});
	await mount("plan-a");
	expect(rows()[0].textContent).toContain("全量重算已停止，所选接入批次未覆盖来源表中的全部记录。");
});

it("runs a binding now and repairs another only through the actions the server allows", async () => {
	await mount();
	const finance = rows().find((row) => row.textContent?.includes("财务规划"));
	const project = rows().find((row) => row.textContent?.includes("项目规划"));
	expect(buttonIn(finance, "修复部署")).toBeUndefined();
	expect(buttonIn(project, "配置并运行")).toBeUndefined();

	await act(async () => buttonIn(finance, "配置并运行")?.click());
	expect(api.runPlanExecutionNow).not.toHaveBeenCalled();
	await act(async () =>
		Array.from(container.querySelectorAll("button"))
			.find((button) => button.textContent === "提交已确认计划")
			?.click(),
	);
	expect(container.textContent).toContain("运行已提交");

	await act(async () =>
		buttonIn(
			rows().find((row) => row.textContent?.includes("项目规划")),
			"修复部署",
		)?.click(),
	);
	expect(api.repairPlanExecutionBinding).toHaveBeenCalledWith("plan-b", "binding-b", 4);
});

it("keeps readable plans when one plan's execution state cannot be read", async () => {
	api.getPlanExecutionWorkspace.mockImplementation(async (planId: string) => {
		if (planId === "plan-b") throw new Error("timeout");
		return { planId, state: "READY", bindings: [binding("binding-a", ["RUN_NOW"])] };
	});

	await mount();

	expect(rows()).toHaveLength(1);
	expect(container.textContent).toContain("有 1 个建模规划的调度状态读取失败");
});

it("shows a retryable error when plans cannot be listed", async () => {
	api.listWarehousePlans.mockRejectedValue(new Error("down"));

	await mount();

	expect(container.querySelector('[role="alert"]')).not.toBeNull();
	const retry = Array.from(container.querySelectorAll("button")).find(
		(item) => item.textContent?.replace(/\s/g, "") === "重新读取",
	);
	api.listWarehousePlans.mockResolvedValue([plan("plan-a", "财务规划")]);
	await act(async () => retry?.click());
	await act(async () => Promise.resolve());
	expect(rows()).toHaveLength(1);
});

it("locates a focused plan after the former fifty-plan boundary", async () => {
	api.listWarehousePlans.mockResolvedValue(Array.from({ length: 61 }, (_, i) => plan(`plan-${i}`, `规划${i}`)));
	await mount("plan-60");
	expect(api.getPlanExecutionWorkspace).toHaveBeenCalledWith("plan-60");
	expect(api.getPlanExecutionWorkspace).toHaveBeenCalledTimes(10);
	expect(container.textContent).toContain("共 61 个规划");
});

it("enables a deployed plan without submitting a run", async () => {
	api.getPlanExecutionWorkspace.mockResolvedValue({
		planId: "plan-a",
		state: "READY",
		bindings: [binding("paused", ["ENABLE"], { state: "DISABLED" })],
	});
	await mount();
	const button = Array.from(container.querySelectorAll("button")).find((button) => button.textContent === "启用运行");
	await act(async () => button?.click());
	expect(api.enablePlanExecution).toHaveBeenCalledWith("plan-a", "paused", 4);
	expect(api.runPlanExecutionNow).not.toHaveBeenCalled();
});

it("links the submitted run using the server-returned DAG and run identities", async () => {
	const onViewRun = vi.fn();
	api.runPlanExecutionNow.mockResolvedValue({
		pipelineRunGroupId: "group-one",
		bindingId: "binding-a",
		bindingVersion: 4,
		triggerType: "MANUAL",
		airflowDagId: "dts_plan_finance",
		airflowRunId: "manual__finance_one",
		status: "SUBMITTED",
		replayed: false,
	});
	await act(async () => root.render(<PlanExecutionSchedulePanel onViewRun={onViewRun} />));
	const finance = rows().find((row) => row.textContent?.includes("财务规划"));
	await act(async () => buttonIn(finance, "配置并运行")?.click());
	await act(async () =>
		Array.from(container.querySelectorAll("button"))
			.find((button) => button.textContent === "提交已确认计划")
			?.click(),
	);
	const view = Array.from(container.querySelectorAll("button")).find(
		(item) => item.textContent?.replace(/\s/g, "") === "查看本次实例",
	);
	expect(view).toBeDefined();
	await act(async () => view?.click());
	expect(onViewRun).toHaveBeenCalledWith("manual__finance_one", "dts_plan_finance");
});
