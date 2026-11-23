// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";
import type { OpsInstance } from "@/api/services/opsService";

const api = vi.hoisted(() => ({
	instances: vi.fn(),
	modelRun: vi.fn(),
	modelTasks: vi.fn(),
	taskInstances: vi.fn(),
	openLogPreview: vi.fn(),
	navigate: vi.fn(),
	scheduleProps: vi.fn(),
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
}));
vi.mock("@/api/platformApi", () => ({ listAirflowTaskInstances: api.taskInstances }));
vi.mock("@/components/log-preview/LogPreviewContext", () => ({
	useLogPreview: () => ({ openLogPreview: api.openLogPreview }),
}));
vi.mock("@/components/journey", () => ({
	JourneyContextBar: () => null,
	JourneyGateEvidenceSummary: () => null,
	buildJourneyUrl: (route: string) => route,
}));
vi.mock("@/components/page-header", () => ({
	PageHeader: ({ title, actions }: { title: string; actions?: React.ReactNode }) => (
		<div>
			<h1>{title}</h1>
			{actions}
		</div>
	),
}));
vi.mock("./PlanExecutionSchedulePanel", () => ({
	PlanExecutionSchedulePanel: (props: { onOpenLogs?: (runId: string, dagId?: string) => void }) => {
		api.scheduleProps(props);
		return <div>调度计划内容</div>;
	},
}));
vi.mock("antd", async (original) => {
	const actual = await original<typeof import("antd")>();
	return {
		...actual,
		Select: ({ value, options, onChange, ...props }: any) => (
			<select aria-label={props["aria-label"]} value={value} onChange={(event) => onChange(event.target.value)}>
				{options.map((option: any) => (
					<option key={option.value} value={option.value}>
						{option.label}
					</option>
				))}
			</select>
		),
	};
});

import OpsInstancesPage from "./OpsInstancesPage";

let root: Root;
let container: HTMLDivElement;
const record = (name: string, extra: Partial<OpsInstance> = {}): OpsInstance => ({
	id: "run-row",
	entryKey: "AIRFLOW_DAG",
	artifactName: name,
	status: "FAILED",
	dagId: "dts_release_build_postgres_primary",
	externalRunId: "manual__one",
	...extra,
});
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
	api.instances.mockResolvedValue([record("构建任务")]);
	api.taskInstances.mockResolvedValue({ task_instances: [] });
});
afterEach(() => {
	act(() => root.unmount());
	container.remove();
	vi.resetAllMocks();
});
async function mount(path = "/ops/instances") {
	await act(async () =>
		root.render(
			<MemoryRouter initialEntries={[path]}>
				<OpsInstancesPage />
			</MemoryRouter>,
		),
	);
}
const buttons = () => Array.from(container.querySelectorAll("button"));
const button = (text: string) => buttons().find((item) => item.textContent?.replace(/\s/g, "") === text);
function deferred<T>() {
	let resolve!: (value: T) => void;
	const promise = new Promise<T>((done) => {
		resolve = done;
	});
	return { promise, resolve };
}

it("changing status queries immediately and does not require a second refresh", async () => {
	await mount();
	const select = Array.from(container.querySelectorAll("select")).find((item) =>
		Array.from(item.options).some((option) => option.value === "SUCCESS"),
	);
	expect(select).toBeDefined();
	await act(async () => {
		if (select) {
			select.value = "SUCCESS";
			select.dispatchEvent(new Event("change", { bubbles: true }));
		}
	});
	expect(api.instances).toHaveBeenLastCalledWith(expect.objectContaining({ status: "SUCCESS" }));
});

it("restores status and exact run focus from the URL", async () => {
	await mount("/ops/instances?status=FAILED&entryKey=AIRFLOW_DAG&runId=manual__one");
	expect(api.instances).toHaveBeenLastCalledWith(
		expect.objectContaining({
			status: "FAILED",
			entryKey: "AIRFLOW_DAG",
			keyword: "manual__one",
		}),
	);
});

it("ignores a slow old response after a newer refresh has completed", async () => {
	const old = deferred<OpsInstance[]>();
	const latest = deferred<OpsInstance[]>();
	api.instances.mockReset().mockReturnValueOnce(old.promise).mockReturnValueOnce(latest.promise);
	await mount();
	await act(async () => button("刷新")?.click());
	await act(async () => latest.resolve([record("最新请求")]));
	expect(container.textContent).toContain("最新请求");
	await act(async () => old.resolve([record("旧请求")]));
	expect(container.textContent).toContain("最新请求");
	expect(container.textContent).not.toContain("旧请求");
});

it("shows a recoverable page error instead of presenting a failed read as an empty result", async () => {
	api.instances.mockRejectedValueOnce(new Error("connection unavailable"));
	await mount();
	expect(container.textContent).toContain("任务实例读取失败");
	expect(button("重新读取")).toBeDefined();
});

it("opens the actual failed step and its observed attempt for a managed model DAG", async () => {
	api.instances.mockResolvedValue([record("dts_release_build_postgres_primary")]);
	api.taskInstances.mockResolvedValue({
		task_instances: [
			{ task_id: "prepare_runtime", state: "success", try_number: 1 },
			{ task_id: "dbt_build", state: "failed", try_number: 3 },
		],
	});
	await mount();
	await act(async () => button("查看日志")?.click());
	expect(api.taskInstances).toHaveBeenCalledWith("dts_release_build_postgres_primary", "manual__one");
	expect(api.openLogPreview).toHaveBeenCalledWith(
		expect.objectContaining({
			dagId: "dts_release_build_postgres_primary",
			dagRunId: "manual__one",
			taskId: "dbt_build",
			tryNumber: 3,
		}),
	);
});

it("reads a plan instance and its steps without relying on synchronized ops records", async () => {
	const dagId = "dts_plan_a";
	api.modelRun.mockResolvedValue(record("预算模型", { dagId, platformStatus: "RUNNING" }));
	api.modelTasks.mockResolvedValue({
		task_instances: [{ task_id: "dbt_build", state: "failed", try_number: 3 }],
	});
	await mount(`/ops/instances?runId=manual__one&dagId=${dagId}`);
	expect(api.modelRun).toHaveBeenCalledWith(dagId, "manual__one");
	expect(api.instances).not.toHaveBeenCalled();
	expect(container.textContent).toContain("预算模型");
	expect(container.textContent).toContain("失败");
	expect(container.textContent).toContain("数据结果待核验");
	await act(async () => button("查看日志")?.click());
	expect(api.modelTasks).toHaveBeenCalledWith(dagId, "manual__one");
	expect(api.taskInstances).not.toHaveBeenCalled();
	expect(api.openLogPreview).toHaveBeenCalledWith(
		expect.objectContaining({ dagId, dagRunId: "manual__one", taskId: "dbt_build", tryNumber: 3 }),
	);
});

it("can read plan steps again after waiting for the steps to appear", async () => {
	const dagId = "dts_plan_a";
	api.modelRun.mockResolvedValue(record("预算模型", { dagId, status: "SUBMITTED" }));
	api.modelTasks
		.mockResolvedValueOnce({ task_instances: [{ task_id: "dbt_build", state: "queued", try_number: 1 }] })
		.mockResolvedValueOnce({ task_instances: [{ task_id: "dbt_build", try_number: 1 }] });
	await mount(`/ops/instances?runId=manual__one&dagId=${dagId}`);
	await act(async () => button("查看日志")?.click());
	expect(container.textContent).toContain("暂无已开始的执行步骤");
	expect(api.openLogPreview).not.toHaveBeenCalled();
	await act(async () => button("查看日志")?.click());
	expect(api.modelTasks).toHaveBeenCalledTimes(2);
	expect(api.openLogPreview).toHaveBeenCalledWith(expect.objectContaining({ dagId, taskId: "dbt_build" }));
});

it("keeps an exact plan read failure distinct from an absent run", async () => {
	api.modelRun.mockRejectedValueOnce(new Error("unavailable")).mockResolvedValueOnce(null);
	await mount("/ops/instances?runId=manual__one&dagId=dts_plan_a");
	expect(container.textContent).toContain("本次模型加工实例读取失败");
	expect(container.textContent).not.toContain("暂未查到本次模型加工实例");
	await act(async () => button("重新读取")?.click());
	expect(container.textContent).toContain("暂未查到本次模型加工实例");
	expect(api.instances).not.toHaveBeenCalled();
});

it("keeps the primary operation area compact and displays business labels", async () => {
	await mount();
	const cell = container.querySelector("tbody tr[data-row-key='run-row'] td:last-child");
	expect(cell).not.toBeNull();
	expect(cell?.querySelectorAll("button").length).toBeLessThanOrEqual(3);
	expect(container.textContent).toContain("失败");
	expect(container.textContent).not.toContain("AIRFLOW_DAG");
	expect(button("更多")).toBeDefined();
});

it("keeps the existing dbt log endpoint reachable for older runs without a DAG identity", async () => {
	api.instances.mockResolvedValue([
		record("历史模型加工", { entryKey: "DBT_RUN", dagId: undefined, externalRunId: "legacy-one" }),
	]);
	await mount();
	await act(async () => button("查看日志")?.click());
	expect(api.taskInstances).not.toHaveBeenCalled();
	expect(api.openLogPreview).toHaveBeenCalledWith(
		expect.objectContaining({ entryKey: "DBT_RUN", dagRunId: "legacy-one" }),
	);
});

it("keeps the ingestion run focus when opening its shared log preview", async () => {
	api.instances.mockResolvedValue([
		record("预算接入", {
			entryKey: "INGESTION_TASK",
			ingestionTaskId: 13,
			executionId: 42,
			dagId: "ingestion_a",
			externalRunId: "ingestion-one",
		}),
	]);
	await mount();
	await act(async () => button("查看日志")?.click());
	expect(api.taskInstances).not.toHaveBeenCalled();
	expect(api.openLogPreview).toHaveBeenCalledWith(
		expect.objectContaining({
			entryKey: "INGESTION_TASK",
			ingestionTaskId: 13,
			executionId: 42,
			dagRunId: "ingestion-one",
		}),
	);
});

it("links directly to the log center from the page header and schedule tab", async () => {
	await mount("/ops/instances?tab=schedule");
	await act(async () => button("日志查看")?.click());
	expect(api.navigate).toHaveBeenCalledWith("/ops/logs");

	const props = api.scheduleProps.mock.lastCall?.[0] as { onOpenLogs?: (runId: string, dagId?: string) => void };
	expect(props?.onOpenLogs).toBeTypeOf("function");
	props?.onOpenLogs?.("run-42", "dts_plan_a");
	expect(api.navigate).toHaveBeenCalledWith("/ops/logs?entryKey=AIRFLOW_DAG&runId=run-42&dagId=dts_plan_a");
});
