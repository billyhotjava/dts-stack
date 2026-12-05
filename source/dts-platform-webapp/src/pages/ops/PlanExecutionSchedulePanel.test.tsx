// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";
import type { PlanExecutionBinding } from "@/api/modelSpecApi";

const api = vi.hoisted(() => ({
	listWarehousePlans: vi.fn(),
	getPlanExecutionWorkspace: vi.fn(),
	getModelingAuthorization: vi.fn(),
	getFixedTaskScope: vi.fn(),
	runPlanExecutionNow: vi.fn(),
	repairPlanExecutionBinding: vi.fn(),
	listPlanExecutionPublications: vi.fn(),
	enablePlanExecution: vi.fn(),
	deployPlanExecution: vi.fn(),
	listModelRunTasks: vi.fn(),
	listAirflowTaskInstances: vi.fn(),
	openLogPreview: vi.fn(),
	runReceipt: vi.fn(),
}));

vi.mock("@/api/services/opsService", async (importOriginal) => ({
	...(await importOriginal<typeof import("@/api/services/opsService")>()),
	listModelRunTasks: api.listModelRunTasks,
}));
vi.mock("@/api/platformApi", async (importOriginal) => ({
	...(await importOriginal<typeof import("@/api/platformApi")>()),
	listAirflowTaskInstances: api.listAirflowTaskInstances,
}));
vi.mock("@/components/log-preview/LogPreviewContext", () => ({
	useLogPreview: () => ({ openLogPreview: api.openLogPreview }),
}));
vi.mock("@/api/warehousePlanApi", () => ({ listWarehousePlans: api.listWarehousePlans }));
vi.mock("@/api/modelingAccessApi", () => ({ getModelingAuthorization: api.getModelingAuthorization }));
vi.mock("@/api/planExecutionScopeApi", () => ({ getFixedTaskScope: api.getFixedTaskScope }));
vi.mock("@/api/modelSpecApi", () => ({
	getPlanExecutionWorkspace: api.getPlanExecutionWorkspace,
	runPlanExecutionNow: api.runPlanExecutionNow,
	repairPlanExecutionBinding: api.repairPlanExecutionBinding,
	listPlanExecutionPublications: api.listPlanExecutionPublications,
	enablePlanExecution: api.enablePlanExecution,
	deployPlanExecution: api.deployPlanExecution,
}));
vi.mock("./ModelRunPlanDialog", () => ({
	ModelRunPlanDialog: ({
		initialMode,
		onSubmitted,
	}: {
		initialMode?: string;
		onSubmitted: (value: unknown) => void;
	}) => (
		<button type="button" data-initial-mode={initialMode} onClick={() => onSubmitted(api.runReceipt())}>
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
const runReceipt = {
	pipelineRunGroupId: "group-one",
	bindingId: "binding-a",
	bindingVersion: 4,
	triggerType: "MANUAL",
	airflowDagId: "dts_plan_finance",
	airflowRunId: "manual__finance_one",
	status: "SUBMITTED",
	replayed: false,
};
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
		jobRevision: 1,
		modelCount: 2,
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
	api.getModelingAuthorization.mockResolvedValue({ departments: [] });
	api.enablePlanExecution.mockResolvedValue({});
	api.runPlanExecutionNow.mockResolvedValue({});
	api.repairPlanExecutionBinding.mockResolvedValue({});
	api.runReceipt.mockReturnValue(runReceipt);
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

it("identifies same-named planning scopes in the table and picker and reads exact model scope on request", async () => {
	api.listWarehousePlans.mockResolvedValue([
		{ ...plan("finance", "部门公共层"), ownerDepartmentId: "1202" },
		{ ...plan("planning", "部门公共层"), ownerDepartmentId: "1204" },
	]);
	api.getModelingAuthorization.mockResolvedValue({
		departments: [
			{ code: "1202", name: "财务部" },
			{ code: "1204", name: "规划部" },
		],
	});
	api.getPlanExecutionWorkspace.mockImplementation(async (planId: string) => ({
		bindings: [binding(`${planId}-run`, [])],
	}));
	api.getFixedTaskScope.mockResolvedValue([
		{
			modelSpecId: "monthly-budget",
			modelName: "预算月报",
			targetIdentifier: "biz_ads_budget_month",
			modelRevision: 1,
			implementationRevision: 2,
			publicationKind: "STRUCTURE_BUILD",
		},
	]);
	api.listPlanExecutionPublications.mockImplementation(async (planId: string) => [
		{
			candidateId: `${planId}-candidate`,
			environment: "dev",
			executionTargetKey: "postgres-primary",
			canDeploy: true,
			entries:
				planId === "finance"
					? [{ releaseId: "67d31072-0642-4a73-9a31-cbfb477ff4cb", name: "预算月报", modelRevision: 1 }]
					: [
							{ releaseId: "2d8fa014-e7dc-4e9a-975d-c81965467283", name: "进度月报", modelRevision: 1 },
							{ releaseId: "b388b9df-dce3-4b72-807a-de7b075b360e", name: "风险月报", modelRevision: 1 },
						],
		},
	]);

	await mount();
	const financeRow = container.querySelector('tr[data-row-key="finance-run"]');
	const planningRow = container.querySelector('tr[data-row-key="planning-run"]');
	expect(financeRow?.textContent).toContain("财务部 · 部门公共层");
	expect(planningRow?.textContent).toContain("规划部 · 部门公共层");
	expect(api.getModelingAuthorization).toHaveBeenCalledTimes(1);
	expect(api.getFixedTaskScope).not.toHaveBeenCalled();

	const deploymentSelector = container
		.querySelector('input[aria-label="选择部署版本"]')
		?.closest(".ant-select-selector");
	await act(async () => deploymentSelector?.dispatchEvent(new MouseEvent("mousedown", { bubbles: true })));
	const options = [...document.body.querySelectorAll<HTMLElement>(".ant-select-item-option")];
	expect(options.map((option) => option.textContent)).toEqual([
		expect.stringMatching(/财务部 · 部门公共层.*开发环境 · postgres-primary/),
		expect.stringMatching(/规划部 · 部门公共层.*开发环境 · postgres-primary/),
	]);
	await act(async () => options[1].click());
	const modelInput = container.querySelector<HTMLInputElement>('input[aria-label="选择本次执行的模型"]');
	expect(modelInput).not.toBeNull();
	await act(async () =>
		modelInput?.closest(".ant-select-selector")?.dispatchEvent(new MouseEvent("mousedown", { bubbles: true })),
	);
	const modelLabels = () =>
		[...document.body.querySelectorAll(".ant-select-item-option")]
			.map((option) => option.textContent)
			.filter((label) => label?.endsWith(" · 模型 V1"));
	expect(modelLabels()).toEqual(["进度月报 · 模型 V1", "风险月报 · 模型 V1"]);

	await act(async () => {
		Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set?.call(modelInput, "进度");
		modelInput?.dispatchEvent(new Event("input", { bubbles: true }));
	});
	expect(modelLabels()).toEqual(["进度月报 · 模型 V1"]);

	const modelScope = buttonIn(financeRow ?? undefined, "查看模型范围（2）");
	expect(modelScope).toBeDefined();
	await act(async () => modelScope?.click());
	expect(api.getFixedTaskScope).toHaveBeenCalledExactlyOnceWith("finance", "finance-run");
	const scope = container.querySelector('section[aria-label="调度模型范围"]');
	expect(scope?.textContent).toMatch(/财务部 · 部门公共层 · 任务 r1.*调度模型范围/);
	expect(scope?.textContent).toContain("预算月报");
	const scopeCells = Array.from(scope?.querySelectorAll("td") ?? [], (cell) => cell.textContent);
	expect(scopeCells).toEqual(expect.arrayContaining(["V1", "V2"]));
	expect(scope?.textContent).toContain("biz_ads_budget_month");
	expect(modelScope?.getAttribute("aria-expanded")).toBe("true");
});

it("distinguishes two never-run tasks in the same plan using task dates and exact bound models", async () => {
	const early = "2026-11-23T00:00:00Z";
	const deployed = "2026-11-23T00:00:10Z";
	const later = "2026-11-23T01:00:00Z";
	api.listWarehousePlans.mockResolvedValue([plan("plan-a", "财务规划")]);
	api.getPlanExecutionWorkspace.mockResolvedValue({
		bindings: [
			binding("finance-87654321", [], {
				jobRevision: 1,
				modelCount: 17,
				createdAt: early,
				lastDeploymentAt: deployed,
			}),
			binding("finance-12345678", [], {
				jobRevision: 2,
				modelCount: 17,
				createdAt: later,
				lastDeploymentAt: null,
				defaultBinding: true,
			}),
		],
	});
	api.getFixedTaskScope.mockImplementation(async (_planId: string, bindingId: string) => [
		{
			modelSpecId: bindingId,
			modelName: bindingId === "finance-12345678" ? "新版预算" : "旧版预算",
			modelRevision: 1,
			implementationRevision: 1,
			targetIdentifier: "ads_budget",
		},
	]);
	await mount();

	const [older, newer] = rows();
	expect(older.textContent).toContain("编号尾号 87654321");
	expect(newer.textContent).toContain("编号尾号 12345678");
	expect(newer.textContent).toContain("任务 r2");
	expect(newer.textContent).toContain("默认加工任务");
	expect(older.textContent).toContain("暂无运行记录");
	expect(Array.from(older.querySelectorAll("time"), (time) => time.dateTime)).toEqual([early, deployed]);
	expect(Array.from(newer.querySelectorAll("time"), (time) => time.dateTime)).toEqual([later]);
	expect(newer.textContent).toContain("最近部署 暂无记录");
	expect(api.getFixedTaskScope).not.toHaveBeenCalled();

	await act(async () => buttonIn(newer, "查看模型范围（17）")?.click());
	const scope = () => container.querySelector('section[aria-label="调度模型范围"]');
	expect(scope()?.textContent).toContain("新版预算");
	expect(scope()?.textContent).toContain("任务 r2");
	expect(api.getFixedTaskScope).toHaveBeenNthCalledWith(1, "plan-a", "finance-12345678");

	await act(async () => buttonIn(older, "查看模型范围（17）")?.click());
	expect(scope()?.textContent).toContain("旧版预算");
	expect(scope()?.textContent).not.toContain("新版预算");
	expect(api.getFixedTaskScope).toHaveBeenNthCalledWith(2, "plan-a", "finance-87654321");

	await act(async () => buttonIn(older, "收起模型范围（17）")?.click());
	expect(scope()).toBeNull();
});

it("restores department names on explicit refresh after a directory outage", async () => {
	api.listWarehousePlans.mockResolvedValue([{ ...plan("finance", "部门公共层"), ownerDepartmentId: "1202" }]);
	api.getPlanExecutionWorkspace.mockResolvedValue({ bindings: [] });
	api.getModelingAuthorization
		.mockRejectedValueOnce({ response: { status: 503 } })
		.mockResolvedValue({ departments: [{ code: "1202", name: "财务部" }] });
	api.listPlanExecutionPublications.mockResolvedValue([
		{
			candidateId: "finance-candidate",
			environment: "dev",
			executionTargetKey: "postgres-primary",
			canDeploy: true,
			entries: [{ releaseId: "67d31072-0642-4a73-9a31-cbfb477ff4cb", name: "预算月报", modelRevision: 1 }],
		},
	]);

	await mount();
	const deploymentInput = container.querySelector('input[aria-label="选择部署版本"]');
	const deploymentSelector = deploymentInput?.closest(".ant-select-selector");
	await act(async () => deploymentSelector?.dispatchEvent(new MouseEvent("mousedown", { bubbles: true })));
	expect(document.body.querySelector(".ant-select-item-option")?.textContent).toContain("部门 1202 · 部门公共层");

	await act(async () => buttonIn(container, "刷新")?.click());
	if (deploymentInput?.getAttribute("aria-expanded") !== "true") {
		await act(async () => deploymentSelector?.dispatchEvent(new MouseEvent("mousedown", { bubbles: true })));
	}
	expect(document.body.querySelector(".ant-select-item-option")?.textContent).toContain("财务部 · 部门公共层");
});

it("lists each plan's bindings with its state and puts the focused plan first", async () => {
	await mount("plan-b");

	expect(rows().map((row) => row.textContent?.includes("项目规划"))).toEqual([true, false]);
	expect(rows()[0].textContent).toContain("异常");
	expect(rows()[0].textContent).toContain("DAG 未注册");
	expect(rows()[1].textContent).toContain("仅手动运行");
});

it("shows the active run's start and completed run's end without mixing different runs", async () => {
	const activeStart = "2026-11-23T09:00:03Z";
	const partialEnd = "2026-11-23T09:00:05Z";
	const completedStart = "2026-11-23T08:00:00Z";
	const completedEnd = "2026-11-23T08:00:20Z";
	api.listWarehousePlans.mockResolvedValue([plan("plan-a", "财务规划"), plan("plan-b", "项目规划")]);
	api.getPlanExecutionWorkspace.mockImplementation(async (planId: string) => ({
		bindings:
			planId === "plan-a"
				? [
						binding("binding-a", ["STOP_RUN", "PAUSE"], {
							latestOperationalRun: {
								status: "SUBMITTED",
								airflowRunId: "active",
								finishedAt: partialEnd,
							},
							latestDagRun: { dagRunId: "active", state: "running", startedAt: activeStart },
						}),
					]
				: [
						binding("binding-b", ["RUN_NOW"], {
							latestOperationalRun: {
								status: "COMPLETED",
								airflowRunId: "completed",
								startedAt: completedStart,
								finishedAt: completedEnd,
							},
							latestDagRun: { dagRunId: "different", state: "running", startedAt: "2026-11-23T07:59:30Z" },
						}),
					],
	}));
	await mount();

	const finance = rows().find((row) => row.textContent?.includes("财务规划"));
	const project = rows().find((row) => row.textContent?.includes("项目规划"));
	expect(finance?.textContent).toContain("运行中");
	expect(Array.from(finance?.querySelectorAll("time") ?? [], (time) => time.dateTime)).toEqual([activeStart]);
	expect(finance?.textContent).not.toContain("结束");
	expect(buttonIn(finance, "重新计算")).toBeUndefined();

	expect(project?.textContent).toContain("已完成");
	expect(project?.textContent).toContain("耗时 20.0 秒");
	expect(Array.from(project?.querySelectorAll("time") ?? [], (time) => time.dateTime)).toEqual([
		completedStart,
		completedEnd,
	]);
	expect(buttonIn(project, "重新计算")).toBeDefined();
});

it("shows a newer scheduled run while the platform still shows the previous completion", async () => {
	api.listWarehousePlans.mockResolvedValue([plan("plan-a", "财务规划")]);
	api.getPlanExecutionWorkspace.mockResolvedValue({
		bindings: [
			binding("binding-a", ["RUN_NOW"], {
				latestOperationalRun: {
					status: "COMPLETED",
					airflowRunId: "previous",
					finishedAt: "2026-11-23T08:00:20Z",
				},
				latestDagRun: { dagRunId: "new", state: "running", startedAt: "2026-11-23T09:00:03Z" },
			}),
		],
	});
	await mount();

	const finance = rows()[0];
	expect(finance.textContent).toContain("运行中");
	expect(finance.querySelector("time")?.dateTime).toBe("2026-11-23T09:00:03Z");
	expect(finance.textContent).not.toContain("结束");
	expect(buttonIn(finance, "重新计算")?.disabled).toBe(true);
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
	expect(buttonIn(project, "重新计算")).toBeUndefined();

	await act(async () => buttonIn(finance, "重新计算")?.click());
	expect(container.querySelector("[data-initial-mode]")?.getAttribute("data-initial-mode")).toBe("INITIALIZE");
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
	expect(container.textContent).toContain("「项目规划」已提交部署修复。");
});

it("includes the department name in the repair confirmation notice for department public layer plans", async () => {
	api.listWarehousePlans.mockResolvedValue([{ ...plan("finance", "部门公共层"), ownerDepartmentId: "1202" }]);
	api.getModelingAuthorization.mockResolvedValue({ departments: [{ code: "1202", name: "财务部" }] });
	api.getPlanExecutionWorkspace.mockResolvedValue({
		planId: "finance",
		state: "READY",
		bindings: [
			binding("binding-finance", ["REPAIR_DEPLOYMENT"], {
				state: "DEGRADED",
				primaryBlocker: { code: "DAG_MISSING", message: "DAG 未注册" } as never,
			}),
		],
	});

	await mount();
	const row = Array.from(container.querySelectorAll("tbody tr")).find((item) =>
		item.textContent?.includes("财务部 · 部门公共层"),
	);
	expect(row).toBeDefined();
	await act(async () => buttonIn(row, "修复部署")?.click());

	expect(api.repairPlanExecutionBinding).toHaveBeenCalledWith("finance", "binding-finance", 4);
	expect(container.textContent).toContain("「财务部 · 部门公共层」已提交部署修复。");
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
	await act(async () => root.render(<PlanExecutionSchedulePanel onViewRun={onViewRun} />));
	const finance = rows().find((row) => row.textContent?.includes("财务规划"));
	await act(async () => buttonIn(finance, "重新计算")?.click());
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

it("opens logs for the exact submitted run from its row and allows retry before a step starts", async () => {
	await mount();
	await act(async () => buttonIn(rows()[0], "重新计算")?.click());
	await act(async () => buttonIn(container, "提交已确认计划")?.click());

	const finance = rows().find((row) => row.textContent?.includes("财务规划"));
	expect(finance?.textContent).toContain("已提交");
	expect(finance?.textContent).toContain(`运行编号 ${runReceipt.airflowRunId}`);
	expect(finance?.textContent).not.toContain("暂无运行记录");
	expect(buttonIn(finance, "重新计算")?.hasAttribute("disabled")).toBe(true);
	api.listModelRunTasks
		.mockResolvedValueOnce({ task_instances: [{ task_id: "prepare_runtime", try_number: 0 }] })
		.mockResolvedValueOnce({ task_instances: [{ task_id: "dbt_build", try_number: 2, state: "failed" }] });

	await act(async () => buttonIn(finance, "查看日志")?.click());
	expect(finance?.textContent).toContain("暂无已开始的执行步骤");
	expect(api.openLogPreview).not.toHaveBeenCalled();
	await act(async () => buttonIn(finance, "查看日志")?.click());
	expect(api.listModelRunTasks).toHaveBeenCalledTimes(2);
	expect(api.listModelRunTasks).toHaveBeenLastCalledWith(runReceipt.airflowDagId, runReceipt.airflowRunId);
	expect(api.openLogPreview).toHaveBeenCalledWith(
		expect.objectContaining({
			dagId: runReceipt.airflowDagId,
			dagRunId: runReceipt.airflowRunId,
			taskId: "dbt_build",
			tryNumber: 2,
		}),
	);
});

it("refreshes only active plans until their run results settle", async () => {
	vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout"] });
	try {
		await mount();
		await act(async () => buttonIn(rows()[0], "重新计算")?.click());
		await act(async () => buttonIn(container, "提交已确认计划")?.click());
		const latest = {
			pipelineRunGroupId: runReceipt.pipelineRunGroupId,
			airflowRunId: runReceipt.airflowRunId,
		};
		api.getPlanExecutionWorkspace.mockResolvedValue({
			bindings: [binding("binding-a", ["RUN_NOW"], { latestOperationalRun: { ...latest, status: "COMPLETED" } })],
		});

		await act(async () => vi.advanceTimersByTimeAsync(5000));
		expect(api.getPlanExecutionWorkspace.mock.calls.map(([id]) => id)).toEqual(["plan-a", "plan-b", "plan-a"]);
		expect(rows()[0].textContent).toContain("已完成");
		expect(buttonIn(rows()[0], "重新计算")?.hasAttribute("disabled")).toBe(false);
		await act(async () => vi.advanceTimersByTimeAsync(10000));
		expect(api.getPlanExecutionWorkspace).toHaveBeenCalledTimes(3);
		expect(api.listPlanExecutionPublications).toHaveBeenCalledTimes(2);
	} finally {
		vi.useRealTimers();
	}
});

it("keeps historical release-build logs on the existing Airflow task API", async () => {
	const dagId = "dts_release_build_historical";
	api.getPlanExecutionWorkspace.mockResolvedValue({
		bindings: [
			binding("binding-a", [], {
				airflowDagId: dagId,
				latestDagRun: { dagRunId: "historic-run", state: "success" },
			}),
		],
	});
	api.listWarehousePlans.mockResolvedValue([plan("plan-a", "财务规划")]);
	api.listAirflowTaskInstances.mockResolvedValue({
		task_instances: [{ task_id: "dbt_build", try_number: 1, state: "success" }],
	});
	await mount();

	await act(async () => buttonIn(rows()[0], "查看日志")?.click());
	expect(api.listAirflowTaskInstances).toHaveBeenCalledExactlyOnceWith(dagId, "historic-run");
	expect(api.listModelRunTasks).not.toHaveBeenCalled();
	expect(api.openLogPreview).toHaveBeenCalledWith(
		expect.objectContaining({ dagId, dagRunId: "historic-run", taskId: "dbt_build" }),
	);
});

it("shows the scheduler outcome separately while the data write still requires confirmation", async () => {
	const schedulerStart = "2026-11-23T07:00:04Z";
	const schedulerEnd = "2026-11-23T07:00:48Z";
	api.getPlanExecutionWorkspace.mockImplementation(async (planId: string) => ({
		bindings:
			planId === "plan-a"
				? [
						binding("binding-a", ["RECOVER_RUN"], {
							latestOperationalRun: {
								status: "UNKNOWN",
								airflowRunId: "same-run",
								errorCode: "MODEL_RUN_COMMIT_STATE_UNKNOWN",
								startedAt: "2026-11-23T07:00:00Z",
								finishedAt: "2026-11-23T07:00:40Z",
							},
							latestDagRun: {
								dagRunId: "same-run",
								state: "failed",
								startedAt: schedulerStart,
								finishedAt: schedulerEnd,
							},
						}),
					]
				: [binding("binding-b", [], { runHistoryUnavailable: true })],
	}));

	await mount();
	expect(rows()[0].textContent).toContain("写入结果待核实");
	expect(rows()[0].textContent).toContain("调度执行失败");
	expect(Array.from(rows()[0].querySelectorAll("time"), (time) => time.dateTime)).toEqual([
		schedulerEnd,
		schedulerStart,
	]);
	expect(rows()[1].textContent).toContain("运行记录暂时无法读取");
	expect(rows()[1].textContent).not.toContain("暂无运行记录");
});

it("reports the failed terminal result of an idempotent replay", async () => {
	api.runReceipt.mockReturnValue({ ...runReceipt, status: "FAILED", replayed: true });
	await mount();
	await act(async () => buttonIn(rows()[0], "重新计算")?.click());
	await act(async () => buttonIn(container, "提交已确认计划")?.click());

	expect(container.textContent).toContain("已核对原运行。本次运行已失败");
	expect(container.textContent).not.toContain("运行已提交");
	expect(buttonIn(rows()[0], "查看日志")).toBeDefined();
	expect(buttonIn(container, "查看本次实例")).toBeUndefined();
});

it("opens the log center directly for a scheduled model run when onOpenLogs is provided", async () => {
	const onOpenLogs = vi.fn();
	await act(async () => root.render(<PlanExecutionSchedulePanel onOpenLogs={onOpenLogs} />));
	const finance = rows().find((row) => row.textContent?.includes("财务规划"));
	await act(async () => buttonIn(finance, "重新计算")?.click());
	await act(async () => buttonIn(container, "提交已确认计划")?.click());

	const logCenterBtn = buttonIn(
		rows().find((row) => row.textContent?.includes("财务规划")),
		"日志中心",
	);
	expect(logCenterBtn).toBeDefined();
	await act(async () => logCenterBtn?.click());
	expect(onOpenLogs).toHaveBeenCalledWith(runReceipt.airflowRunId, runReceipt.airflowDagId);
});
