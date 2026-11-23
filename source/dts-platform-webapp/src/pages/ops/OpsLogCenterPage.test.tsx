// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";

const api = vi.hoisted(() => ({
	instances: vi.fn(),
	tasks: vi.fn(),
	log: vi.fn(),
	modelRun: vi.fn(),
	modelTasks: vi.fn(),
	modelLog: vi.fn(),
	preview: vi.fn(),
	navigate: vi.fn(),
	canAccessRoute: vi.fn(),
}));
vi.mock("react-router", async (original) => ({
	...(await original<typeof import("react-router")>()),
	useNavigate: () => api.navigate,
}));
vi.mock("@/api/services/opsService", async (original) => ({
	...(await original<typeof import("@/api/services/opsService")>()),
	default: { instances: api.instances },
	getModelRunInstance: api.modelRun,
	listModelRunTasks: api.modelTasks,
	getModelRunTaskLog: api.modelLog,
}));
vi.mock("@/api/platformApi", () => ({ listAirflowTaskInstances: api.tasks, getDbtRunLog: api.log }));
vi.mock("@/components/log-preview/LogPreviewContext", () => ({
	useLogPreview: () => ({ openLogPreview: api.preview }),
}));
vi.mock("@/hooks/useMenuRouteAccess", () => ({
	useMenuRouteAccess: () => api.canAccessRoute,
}));
vi.mock("@/components/page-header", () => ({
	PageHeader: ({ title, onBack, backLabel = "返回" }: { title: string; onBack?: () => void; backLabel?: string }) => (
		<div>
			{onBack ? (
				<button aria-label={backLabel} onClick={onBack} type="button">
					{backLabel}
				</button>
			) : null}
			<h1>{title}</h1>
		</div>
	),
}));

import OpsLogCenterPage from "./OpsLogCenterPage";

let root: Root;
let container: HTMLDivElement;
beforeAll(() => {
	Object.defineProperty(window, "matchMedia", {
		writable: true,
		value: (query: string) => ({
			matches: false,
			media: query,
			onchange: null,
			addListener() {},
			removeListener() {},
			addEventListener() {},
			removeEventListener() {},
			dispatchEvent: () => false,
		}),
	});
});
beforeEach(() => {
	api.canAccessRoute.mockImplementation((route) => route === "/ops/instances");
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
	const records = [
		{
			id: "row-a",
			entryKey: "AIRFLOW_DAG",
			artifactName: "任务甲",
			externalRunId: "run-one",
			dagId: "dts_plan_a",
			status: "FAILED",
			platformStatus: "RUNNING",
		},
		{
			id: "row-b",
			entryKey: "AIRFLOW_DAG",
			artifactName: "任务乙",
			externalRunId: "run-one",
			dagId: "dts_plan_b",
			status: "SUCCESS",
		},
	];
	api.instances.mockResolvedValue(records);
	api.modelRun.mockImplementation(
		async (dagId, runId) => records.find((record) => record.dagId === dagId && record.externalRunId === runId) ?? null,
	);
	api.modelTasks.mockResolvedValue({
		task_instances: [
			{ task_id: "dbt_build", state: "success", try_number: 1 },
			{ task_id: "finalize_run", state: "failed", try_number: 3 },
		],
	});
	api.modelLog.mockResolvedValue({ log: "本次运行的日志" });
});
afterEach(() => {
	act(() => root.unmount());
	container.remove();
	vi.resetAllMocks();
});
async function mount(path: string) {
	await act(async () =>
		root.render(
			<MemoryRouter key={path} initialEntries={[path]}>
				<OpsLogCenterPage />
			</MemoryRouter>,
		),
	);
}
it("uses the protected DAG and run identity for a model log deep link", async () => {
	await mount("/ops/logs?entryKey=AIRFLOW_DAG&runId=run-one&dagId=dts_plan_b");
	expect(api.modelRun).toHaveBeenCalledWith("dts_plan_b", "run-one");
	expect(api.instances).not.toHaveBeenCalled();
	expect(container.textContent).toContain("任务乙");
	expect(container.textContent).not.toContain("任务甲");
	expect(api.modelTasks).toHaveBeenCalledWith("dts_plan_b", "run-one");
	expect(api.modelLog).toHaveBeenCalledWith("dts_plan_b", "run-one", "finalize_run", 3);
	expect(api.tasks).not.toHaveBeenCalled();
	expect(api.log).not.toHaveBeenCalled();
	expect(container.textContent).toContain("本次运行的日志");
});
it("honors a linked execution step but derives its actual observed attempt", async () => {
	await mount("/ops/logs?runId=run-one&dagId=dts_plan_a&taskId=dbt_build");
	expect(api.modelLog).toHaveBeenCalledWith("dts_plan_a", "run-one", "dbt_build", 1);
	expect(container.textContent).toContain("数据结果待核验");
});
it("retains the attempt number from the log preview link", async () => {
	await mount("/ops/logs?runId=run-one&dagId=dts_plan_a&taskId=finalize_run&tryNumber=2");
	expect(api.modelLog).toHaveBeenCalledWith("dts_plan_a", "run-one", "finalize_run", 2);
});
it("does not look for logs from steps that have not started", async () => {
	api.modelTasks.mockResolvedValue({ task_instances: [{ task_id: "dbt_build", state: "queued", try_number: 1 }] });
	await mount("/ops/logs?runId=run-one&dagId=dts_plan_a");
	expect(api.modelLog).not.toHaveBeenCalled();
	expect(container.textContent).toContain("暂无已开始的执行步骤");
	expect(container.textContent).not.toContain("[读取失败]");
});
it("reports a protected execution-step query failure separately and allows retrying it", async () => {
	api.modelTasks.mockRejectedValueOnce(new Error("执行记录服务暂不可用"));
	await mount("/ops/logs?runId=run-one&dagId=dts_plan_a");
	expect(container.textContent).toContain("[读取失败] 执行记录服务暂不可用");
	expect(api.modelLog).not.toHaveBeenCalled();
	await act(async () =>
		[...container.querySelectorAll("button")].find((button) => button.textContent === "刷新步骤")?.click(),
	);
	expect(api.modelLog).toHaveBeenCalledWith("dts_plan_a", "run-one", "finalize_run", 3);
});
it("shows a read error when the run query is unavailable", async () => {
	api.instances.mockRejectedValue(new Error("unavailable"));
	await mount("/ops/logs");
	expect(container.textContent).toContain("运行记录读取失败");
});

it("refreshes observed steps after Airflow retries instead of keeping the former attempt", async () => {
	await mount("/ops/logs?runId=run-one&dagId=dts_plan_a");
	api.modelTasks.mockResolvedValue({ task_instances: [{ task_id: "finalize_run", state: "failed", try_number: 4 }] });
	await act(async () =>
		[...container.querySelectorAll("button")].find((button) => button.textContent === "刷新步骤")?.click(),
	);
	expect(api.modelTasks).toHaveBeenCalledTimes(2);
	expect(api.modelLog).toHaveBeenLastCalledWith("dts_plan_a", "run-one", "finalize_run", 4);
});

it("opens older dbt logs through their run identity when no DAG was recorded", async () => {
	api.instances.mockResolvedValue([
		{ id: "legacy", entryKey: "DBT_RUN", artifactName: "历史模型加工", externalRunId: "legacy-one", status: "FAILED" },
	]);
	await mount("/ops/logs?runId=legacy-one");
	await act(async () =>
		[...container.querySelectorAll("button")].find((button) => button.textContent === "查看日志")?.click(),
	);
	expect(api.tasks).not.toHaveBeenCalled();
	expect(api.preview).toHaveBeenCalledWith(expect.objectContaining({ entryKey: "DBT_RUN", dagRunId: "legacy-one" }));
});

it("retains ingestion run focus in the shared log preview", async () => {
	api.instances.mockResolvedValue([
		{
			id: "ingestion",
			entryKey: "INGESTION_TASK",
			artifactName: "预算接入",
			externalRunId: "ingestion-one",
			ingestionTaskId: 13,
			executionId: 42,
			status: "SUCCESS",
		},
	]);
	await mount("/ops/logs?runId=ingestion-one");
	await act(async () =>
		[...container.querySelectorAll("button")].find((button) => button.textContent === "查看日志")?.click(),
	);
	expect(api.preview).toHaveBeenCalledWith(
		expect.objectContaining({
			entryKey: "INGESTION_TASK",
			ingestionTaskId: 13,
			executionId: 42,
			dagRunId: "ingestion-one",
		}),
	);
});

it("navigates back to previous page when history exists and falls back to schedule or instances on direct entry", async () => {
	window.history.replaceState({ idx: 2 }, "", "/");
	await mount("/ops/logs?entryKey=AIRFLOW_DAG&runId=run-one&dagId=dts_plan_a");
	const backButton = container.querySelector<HTMLButtonElement>('button[aria-label="返回"]');
	expect(backButton).not.toBeNull();
	await act(async () => backButton?.click());
	expect(api.navigate).toHaveBeenCalledWith(-1);

	api.navigate.mockClear();
	window.history.replaceState({ idx: 0 }, "", "/");
	await act(async () => backButton?.click());
	expect(api.navigate).toHaveBeenCalledWith("/ops/instances?tab=schedule");

	api.navigate.mockClear();
	await mount("/ops/logs");
	await act(async () => container.querySelector<HTMLButtonElement>('button[aria-label="返回"]')?.click());
	expect(api.navigate).toHaveBeenCalledWith("/ops/instances");
});

it("returns directly to an available operations menu when the instances menu is unavailable", async () => {
	api.canAccessRoute.mockImplementation((route) => route === "/ops/backfill");
	window.history.replaceState({ idx: 0 }, "", "/");
	await mount("/ops/logs?entryKey=AIRFLOW_DAG&runId=run-one&dagId=dts_plan_a");
	await act(async () => container.querySelector<HTMLButtonElement>('button[aria-label="返回"]')?.click());
	expect(api.navigate).toHaveBeenCalledWith("/ops/backfill");
});

it("surfaces permission and service unavailability reasons when run query fails", async () => {
	api.modelRun.mockRejectedValueOnce({ response: { status: 403 } });
	await mount("/ops/logs?entryKey=AIRFLOW_DAG&runId=run-one&dagId=dts_plan_a");
	expect(container.textContent).toContain("运行记录读取失败");
	expect(container.textContent).toContain("无权查看");

	api.instances.mockRejectedValueOnce({ response: { status: 503 } });
	await mount("/ops/logs");
	expect(container.textContent).toContain("运行记录读取失败");
	expect(container.textContent).toContain("服务暂不可用");
});
