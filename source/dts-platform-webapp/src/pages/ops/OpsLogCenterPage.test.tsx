// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";

const api = vi.hoisted(() => ({ instances: vi.fn(), tasks: vi.fn(), log: vi.fn(), preview: vi.fn() }));
vi.mock("@/api/services/opsService", () => ({ default: { instances: api.instances } }));
vi.mock("@/api/platformApi", () => ({ listAirflowTaskInstances: api.tasks, getDbtRunLog: api.log }));
vi.mock("@/components/log-preview/LogPreviewContext", () => ({
	useLogPreview: () => ({ openLogPreview: api.preview }),
}));
vi.mock("@/components/page-header", () => ({ PageHeader: ({ title }: { title: string }) => <h1>{title}</h1> }));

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
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
	api.instances.mockResolvedValue([
		{
			id: "row-a",
			entryKey: "AIRFLOW_DAG",
			artifactName: "任务甲",
			externalRunId: "run-one",
			dagId: "dts_plan_a",
			status: "FAILED",
		},
		{
			id: "row-b",
			entryKey: "AIRFLOW_DAG",
			artifactName: "任务乙",
			externalRunId: "run-one",
			dagId: "dts_plan_b",
			status: "SUCCESS",
		},
	]);
	api.tasks.mockResolvedValue({
		task_instances: [
			{ task_id: "dbt_build", state: "success", try_number: 1 },
			{ task_id: "finalize_run", state: "failed", try_number: 3 },
		],
	});
	api.log.mockResolvedValue("本次运行的日志");
});
afterEach(() => {
	act(() => root.unmount());
	container.remove();
	vi.resetAllMocks();
});
async function mount(path: string) {
	await act(async () =>
		root.render(
			<MemoryRouter initialEntries={[path]}>
				<OpsLogCenterPage />
			</MemoryRouter>,
		),
	);
}
it("uses the shared instance query and exact DAG/run identity for a log deep link", async () => {
	await mount("/ops/logs?entryKey=AIRFLOW_DAG&runId=run-one&dagId=dts_plan_b");
	expect(api.instances).toHaveBeenCalledWith(expect.objectContaining({ entryKey: "AIRFLOW_DAG", keyword: "run-one" }));
	expect(container.textContent).toContain("任务乙");
	expect(container.textContent).not.toContain("任务甲");
	expect(api.tasks).toHaveBeenCalledWith("dts_plan_b", "run-one");
	expect(api.log).toHaveBeenCalledWith("run-one", { dagId: "dts_plan_b", taskId: "finalize_run", tryNumber: 3 });
	expect(container.textContent).toContain("本次运行的日志");
});
it("honors a linked execution step but derives its actual observed attempt", async () => {
	await mount("/ops/logs?runId=run-one&dagId=dts_plan_a&taskId=dbt_build");
	expect(api.log).toHaveBeenCalledWith("run-one", { dagId: "dts_plan_a", taskId: "dbt_build", tryNumber: 1 });
});
it("reports missing execution steps instead of requesting a made-up task ID", async () => {
	api.tasks.mockResolvedValue({ task_instances: [] });
	await mount("/ops/logs?runId=run-one&dagId=dts_plan_a");
	expect(api.log).not.toHaveBeenCalled();
	expect(container.textContent).toContain("未找到本次运行的执行步骤");
});
it("shows a read error when the run query is unavailable", async () => {
	api.instances.mockRejectedValue(new Error("unavailable"));
	await mount("/ops/logs");
	expect(container.textContent).toContain("运行记录读取失败");
});

it("refreshes observed steps after Airflow retries instead of keeping the former attempt", async () => {
	await mount("/ops/logs?runId=run-one&dagId=dts_plan_a");
	api.tasks.mockResolvedValue({ task_instances: [{ task_id: "finalize_run", state: "failed", try_number: 4 }] });
	await act(async () =>
		[...container.querySelectorAll("button")].find((button) => button.textContent === "刷新步骤")?.click(),
	);
	expect(api.tasks).toHaveBeenCalledTimes(2);
	expect(api.log).toHaveBeenLastCalledWith("run-one", { dagId: "dts_plan_a", taskId: "finalize_run", tryNumber: 4 });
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
