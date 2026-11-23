// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter, useLocation } from "react-router";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";
import type { LogPreviewParams } from "./LogPreviewContext";

const api = vi.hoisted(() => ({
	params: null as LogPreviewParams | null,
	ingestion: vi.fn(),
	airflow: vi.fn(),
	modelLog: vi.fn(),
	dbt: vi.fn(),
	close: vi.fn(),
}));
vi.mock("@/api/ingestion", () => ({ ingestionTaskAPI: { getExecutionLog: api.ingestion } }));
vi.mock("@/api/platformApi", () => ({ getAirflowTaskLog: api.airflow, getDbtRunLog: api.dbt }));
vi.mock("@/api/services/opsService", async (original) => ({
	...(await original<typeof import("@/api/services/opsService")>()),
	getModelRunTaskLog: api.modelLog,
}));
vi.mock("./LogPreviewContext", () => ({
	useLogPreview: () => ({ params: api.params, open: true, closeLogPreview: api.close }),
}));

import LogPreviewDrawer from "./LogPreviewDrawer";

let root: Root;
let container: HTMLDivElement;
beforeAll(() => {
	Object.defineProperty(window, "matchMedia", {
		writable: true,
		value: () => ({
			matches: false,
			addListener() {},
			removeListener() {},
			addEventListener() {},
			removeEventListener() {},
		}),
	});
});
beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
	api.ingestion.mockResolvedValue({ log: "接入执行日志" });
	api.airflow.mockResolvedValue({ log: "调度执行日志" });
	api.modelLog.mockResolvedValue({ log: "加工执行日志" });
	api.dbt.mockResolvedValue({ log: "历史模型日志" });
});
afterEach(() => {
	act(() => root.unmount());
	container.remove();
	vi.resetAllMocks();
	api.params = null;
});
async function render() {
	await act(async () =>
		root.render(
			<MemoryRouter>
				<LogPreviewDrawer />
				<LocationEcho />
			</MemoryRouter>,
		),
	);
}
function LocationEcho() {
	const location = useLocation();
	return <output>{location.pathname + location.search}</output>;
}
it("reads ingestion logs using the task and execution identities", async () => {
	api.params = { entryKey: "INGESTION_TASK", ingestionTaskId: 13, executionId: 42 };
	await render();
	expect(api.ingestion).toHaveBeenCalledWith(13, 42, { scope: "all" });
	expect(document.body.textContent).toContain("接入执行日志");
});
it("reports an incomplete ingestion identity without querying a different run", async () => {
	api.params = { entryKey: "INGESTION_TASK", ingestionTaskId: 13 };
	await render();
	expect(api.ingestion).not.toHaveBeenCalled();
	expect(document.body.textContent).toContain("参数不完整");
});
it("preserves the existing dbt endpoint for older runs without DAG metadata", async () => {
	api.params = { entryKey: "DBT_RUN", dagRunId: "legacy-one" };
	await render();
	expect(api.dbt).toHaveBeenCalledWith("legacy-one", { dagId: undefined, taskId: "dbt_run", tryNumber: 1 });
	expect(document.body.textContent).toContain("历史模型日志");
});
it("passes the observed Airflow step and attempt to the generic log endpoint", async () => {
	api.params = { entryKey: "AIRFLOW_DAG", dagId: "etl_dag_a", dagRunId: "run-one", taskId: "dbt_build", tryNumber: 3 };
	await render();
	expect(api.airflow).toHaveBeenCalledWith("etl_dag_a", "run-one", "dbt_build", 3);
	expect(api.dbt).not.toHaveBeenCalled();
	expect(api.modelLog).not.toHaveBeenCalled();
});
it("uses plan-authorized logs and retains the attempt when opening the log center", async () => {
	api.params = { entryKey: "AIRFLOW_DAG", dagId: "dts_plan_a", dagRunId: "run-one", taskId: "dbt_build", tryNumber: 2 };
	api.modelLog.mockRejectedValueOnce(new Error("日志服务暂不可用"));
	await render();
	expect(document.body.textContent).toContain("日志服务暂不可用");
	const button = (label: string) =>
		Array.from(document.body.querySelectorAll("button")).find((item) => item.textContent?.includes(label));
	await act(async () => button("刷新日志")?.click());
	expect(api.modelLog).toHaveBeenLastCalledWith("dts_plan_a", "run-one", "dbt_build", 2);
	expect(document.body.textContent).toContain("加工执行日志");
	expect(api.airflow).not.toHaveBeenCalled();
	expect(api.dbt).not.toHaveBeenCalled();
	await act(async () => button("在日志中心打开")?.click());
	expect(container.querySelector("output")?.textContent).toBe(
		"/ops/logs?entryKey=AIRFLOW_DAG&runId=run-one&dagId=dts_plan_a&taskId=dbt_build&tryNumber=2",
	);
});
it("ignores a slow previous log after the selected run changes", async () => {
	let resolveOld!: (value: { log: string }) => void;
	api.airflow.mockReturnValueOnce(
		new Promise((resolve) => {
			resolveOld = resolve;
		}),
	);
	api.params = { entryKey: "AIRFLOW_DAG", dagId: "dag-a", dagRunId: "old-run", taskId: "dbt_build" };
	await render();
	api.params = { entryKey: "AIRFLOW_DAG", dagId: "dag-a", dagRunId: "new-run", taskId: "dbt_build" };
	api.airflow.mockResolvedValue({ log: "新运行日志" });
	await render();
	await act(async () => resolveOld({ log: "旧运行日志" }));
	expect(document.body.textContent).toContain("新运行日志");
	expect(document.body.textContent).not.toContain("旧运行日志");
});
it("highlights the exact offending column when Addax dirty data reports varchar overflow", async () => {
	const longValue = "长".repeat(512);
	api.params = { entryKey: "INGESTION_TASK", ingestionTaskId: 13, executionId: 42 };
	api.ingestion.mockResolvedValue({
		log: [
			`INSERT INTO public.ods_quality_measure_v2 (project_no, subsystem, measure_content) VALUES (?, ?, ?)`,
			`ERROR StdoutPluginCollector - The dirty data: {"exception":"ERROR: value too long for type character varying(500)","record":[{"byteSize":11,"rawData":"XM-2026-C10","type":"STRING"},{"byteSize":5,"rawData":"试验分系统","type":"STRING"},{"byteSize":1024,"rawData":"${longValue}","type":"STRING"}]}`,
		].join("\n"),
	});
	await render();
	expect(document.body.textContent).toContain("报错列定位");
	expect(document.body.textContent).toContain(
		"第 3 列「measure_content」（字符长度 512，超过 character varying(500) 限制）",
	);
});
