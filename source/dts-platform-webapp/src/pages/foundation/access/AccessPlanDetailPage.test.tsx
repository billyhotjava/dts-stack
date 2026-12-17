// @vitest-environment jsdom

import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import AccessPlanDetailPage from "./AccessPlanDetailPage";

const fixture = vi.hoisted(() => ({
	taskId: 66,
	latest: vi.fn(),
	facts: vi.fn(),
	getTask: vi.fn(),
	getRevisions: vi.fn(),
	template: vi.fn(),
	columns: vi.fn(),
	align: vi.fn(),
	diagInfo: vi.fn(),
	diagnoseTask: vi.fn(),
	diagEvents: vi.fn(),
	router: { push: vi.fn(), replace: vi.fn() },
}));

vi.mock("@/api/ingestion", () => ({
	ingestionTaskAPI: {
		getTask: fixture.getTask,
		getLatestExecution: fixture.latest,
		getTaskRevisions: fixture.getRevisions,
		alignTaskTemplate: fixture.align,
		getApiDiagnosticInfo: fixture.diagInfo,
		diagnoseTask: fixture.diagnoseTask,
		getApiDiagnosticEvents: fixture.diagEvents,
	},
}));
vi.mock("@/api/ingestionFacts", () => ({ getIngestionFacts: fixture.facts }));
vi.mock("@/api/odsTemplateApi", () => ({ getOdsTemplate: fixture.template }));
vi.mock("@/api/sql-workbench", () => ({ listColumns: fixture.columns }));
vi.mock("@/routes/hooks", () => ({
	useParams: () => ({ taskId: String(fixture.taskId) }),
	useRouter: () => fixture.router,
}));
vi.mock("@/components/page-header", () => ({
	PageHeader: ({ title, actions }: { title: string; actions: ReactNode }) => (
		<header>
			{title}
			{actions}
		</header>
	),
}));
vi.mock("./shared/ExecutionHistoryTable", () => ({ default: () => null }));
vi.mock("./AccessGovernancePanels", () => ({ AccessQualityPanel: () => null }));
vi.mock("./useAccessPlanWizard", () => ({
	safeAccessPlanErrorMessage: (_error: unknown, fallback: string) => fallback,
}));
vi.mock("./multiSourceIngestionApi", () => ({
	getRealtimeTaskStatus: vi.fn(async (taskId: number) => ({
		taskId,
		mode: "DB_MICRO_BATCH",
		status: "IDLE",
		intervalSeconds: 10,
		config: {},
	})),
	startRealtimeTask: vi.fn(),
	stopRealtimeTask: vi.fn(),
	triggerRealtimeTaskOnce: vi.fn(),
}));

const preparing = { id: 233, taskId: 66, executionId: "preparing-7b8bd18b", status: "PREPARING" };
const failed = {
	...preparing,
	status: "FAILED",
	errorMessage: "MODEL_REFRESH_TARGET_CHANGED：目标表版本已变化，请重新核对接入配置。",
};
const failedExplanation = "目标表版本已变化，请重新核对接入配置。";

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	window.matchMedia ??= (media: string) => ({
		matches: false,
		media,
		onchange: null,
		addListener() {},
		removeListener() {},
		addEventListener() {},
		removeEventListener() {},
		dispatchEvent: () => false,
	});
	vi.useFakeTimers();
	fixture.taskId = 66;
	fixture.latest.mockReset().mockResolvedValue(preparing);
	fixture.getTask
		.mockReset()
		.mockImplementation(async (id: number) => ({ id, name: `接入任务 ${id}`, status: "active" }));
	fixture.getRevisions.mockReset().mockResolvedValue([]);
	fixture.template.mockReset();
	fixture.columns.mockReset();
	fixture.align.mockReset();
	fixture.diagInfo.mockReset();
	fixture.diagnoseTask.mockReset();
	fixture.diagEvents.mockReset();
	fixture.facts.mockReset().mockImplementation(async (taskId: number) => ({
		taskId,
		configuredTarget: { ownership: "SOURCE_MANAGED" },
		latestAttempt: taskId === 66 ? preparing : null,
		lastCommittedBatch: null,
	}));
	host = document.createElement("div");
	document.body.append(host);
	root = createRoot(host);
});

afterEach(async () => {
	await act(async () => root.unmount());
	host.remove();
	vi.useRealTimers();
});

const renderDetail = (initialEntries?: string[]) =>
	act(async () =>
		root.render(
			<MemoryRouter initialEntries={initialEntries}>
				<AccessPlanDetailPage />
			</MemoryRouter>,
		),
	);
const runCard = () =>
	[...host.querySelectorAll("section")].find((section) => section.querySelector("h2")?.textContent === "最近运行");
const dataCard = () => host.querySelector(".ant-card");

it("uses Beijing time for the task modification and both execution timestamps", async () => {
	fixture.getTask.mockResolvedValue({
		id: 66,
		name: "离线文件接入",
		status: "active",
		lastModifiedDate: "2026-11-23T22:50:55Z",
	});
	fixture.latest.mockResolvedValue({ ...failed, startTime: "2026-11-23T22:50:29Z" });
	fixture.facts.mockResolvedValue({
		taskId: 66,
		configuredTarget: { ownership: "SOURCE_MANAGED" },
		latestAttempt: failed,
		lastCommittedBatch: {
			execution: { id: 257, endTime: "2026-11-23T14:17:32Z", rowsWritten: 83 },
			targetTables: [],
			referenceStatus: "KNOWN",
		},
	});

	await renderDetail();

	expect(host.textContent).toContain("2026/11/24 06:50:55");
	expect(runCard()?.textContent).toContain("2026/11/24 06:50:29");
	expect(dataCard()?.textContent).toContain("2026/11/23 22:17:32");
});

it("refreshes an active run to its terminal status and shows the backend failure explanation", async () => {
	fixture.latest.mockResolvedValueOnce(preparing).mockResolvedValue(failed);
	await renderDetail();
	expect(runCard()?.textContent).toContain("准备中");

	await act(async () => vi.advanceTimersByTimeAsync(15_000));
	expect(runCard()?.textContent).toContain("失败");
	expect(runCard()?.textContent).toContain(preparing.executionId);
	expect(runCard()?.textContent).toContain(failedExplanation);
	expect(runCard()?.textContent).not.toContain("MODEL_REFRESH_TARGET_CHANGED");
	expect(fixture.latest).toHaveBeenCalledTimes(2);

	await act(async () => vi.advanceTimersByTimeAsync(60_000));
	expect(fixture.latest).toHaveBeenCalledTimes(2);
});

it.each(["FILE_TARGET_SOURCE_CONFIRMATION_REQUIRED", "FILE_BATCH_ALREADY_IMPORTED"])(
	"shows the file write failure without its %s code",
	async (code) => {
		const explanation = "请核对原接入任务已写入的数据。";
		fixture.latest.mockResolvedValue({ ...failed, errorMessage: `${code}：${explanation}` });
		await renderDetail();
		expect(runCard()?.textContent).toContain(explanation);
		expect(runCard()?.textContent).not.toContain(code);
	},
);

it("refreshes the latest execution when data status is refreshed without mixing environment-scoped attempts", async () => {
	fixture.latest
		.mockResolvedValueOnce({ ...preparing, id: 232, executionId: "real-run-232", status: "SUCCESS" })
		.mockResolvedValue(failed);
	fixture.facts.mockImplementation(async (taskId: number) => ({
		taskId,
		configuredTarget: { ownership: "SOURCE_MANAGED" },
		latestAttempt: { id: 220, executionId: "environment-run-220", status: "SUCCESS" },
		lastCommittedBatch: null,
	}));
	await renderDetail();
	expect(runCard()?.textContent).toContain("real-run-232");
	const refresh = dataCard()?.querySelector("button");
	expect(refresh?.textContent?.replace(/\s/g, "")).toBe("刷新");

	await act(async () => refresh?.click());
	expect(fixture.latest).toHaveBeenLastCalledWith(66);
	expect(fixture.latest).toHaveBeenCalledTimes(2);
	expect(runCard()?.textContent).toContain(failedExplanation);
	expect(dataCard()?.textContent).toContain("environment-run-220");
});

it("discards a pending latest-execution response after navigation", async () => {
	let resolveOldRun: (value: typeof failed) => void = () => {};
	fixture.latest.mockImplementation(async (taskId: number) => ({
		id: 234,
		taskId,
		executionId: "next-task-run",
		status: "SUCCESS",
	}));
	fixture.latest.mockResolvedValueOnce(preparing).mockImplementationOnce(
		() =>
			new Promise((resolve) => {
				resolveOldRun = resolve;
			}),
	);
	await renderDetail();
	await act(async () => vi.advanceTimersByTimeAsync(15_000));
	expect(fixture.latest).toHaveBeenCalledTimes(2);

	fixture.taskId = 67;
	await renderDetail();
	expect(runCard()?.textContent).toContain("next-task-run");
	await act(async () => resolveOldRun(failed));
	expect(runCard()?.textContent).toContain("next-task-run");
	expect(runCard()?.textContent).not.toContain(failedExplanation);
});

const prepareTemplateTask = () => {
	fixture.taskId = 67;
	fixture.latest.mockResolvedValue(null);
	fixture.getTask.mockResolvedValue({
		id: 67,
		name: "项目经费",
		status: "active",
		sourceType: "txtfilereader",
		sourceConfig: {
			_autoId: true,
			_fileColumns: [{ safeName: "project_code", name: "source_project", label: "项目编号", type: "text" }],
			_fileLanding: { columns: [{ name: "resp_person", type: "text" }] },
		},
		destinationConfig: {
			odsTemplateRef: { templateId: "ods-1", templateCode: "budget", tableName: "ods_budget", revision: 2 },
		},
	});
	fixture.facts.mockResolvedValue({
		taskId: 67,
		configuredTarget: {
			ownership: "SOURCE_MANAGED",
			dataSourceId: "warehouse",
			schemaName: "finance",
			tableName: "ods_budget",
		},
		latestAttempt: null,
		lastCommittedBatch: null,
	});
	fixture.template.mockResolvedValue({
		id: "ods-1",
		code: "budget",
		tableName: "ods_budget",
		revision: 2,
		columns: [
			{ name: "id", dataType: "bigint" },
			{ name: "project_code", dataType: "text" },
			{ name: "resp_person", dataType: "text" },
		],
	});
};

const findButton = (text: string) =>
	[...host.querySelectorAll("button")].find((button) => button.textContent?.replace(/\s/g, "") === text);

it("uses the actual non-public target structure and distinguishes an existing unmapped field", async () => {
	prepareTemplateTask();
	fixture.columns.mockResolvedValue([
		{ name: "id", type: "bigint" },
		{ name: "project_code", type: "text" },
		{ name: "resp_person", type: "text" },
	]);
	await renderDetail();
	expect(fixture.columns).toHaveBeenCalledWith("warehouse", "finance", "ods_budget", { suppressErrorToast: true });
	expect(host.textContent).toContain("已核对目标表结构，无需自动补齐");
	expect(host.textContent).toContain("当前文件未映射模板字段 resp_person");
	expect(findButton("按模板补齐")).toBeUndefined();
	await act(async () => findButton("编辑字段映射")?.click());
	expect(fixture.router.push).toHaveBeenLastCalledWith("/foundation/data-sources/access/new?kind=file&editId=67");
});

it.each([false, true])(
	"explains bounded text widening without hiding missing columns (missing: %s)",
	async (missing) => {
		prepareTemplateTask();
		fixture.columns.mockResolvedValue([
			{ name: "id", type: "bigint" },
			{ name: "project_code", type: "character varying", columnSize: 500 },
			...(missing ? [] : [{ name: "resp_person", type: "text" }]),
		]);

		await renderDetail();

		const notice = [...host.querySelectorAll(".ant-alert")].find((alert) =>
			alert.textContent?.includes("参考 ODS 模板"),
		);
		expect(notice?.classList.contains(missing ? "ant-alert-warning" : "ant-alert-info")).toBe(true);
		expect(notice?.textContent).toContain("project_code：varchar(500) → text");
		if (missing) {
			expect(notice?.textContent).toContain("可新增 1 列");
		} else {
			expect(notice?.textContent).toContain("超长内容需先扩容再导入");
		}
		expect(findButton("按模板补齐")).toBeDefined();
	},
);

it("reports a no-op after the detail reload even when the physical metadata read is forbidden", async () => {
	prepareTemplateTask();
	fixture.columns.mockRejectedValue(new Error("403"));
	fixture.align.mockResolvedValue({ taskId: 67, tableCreated: false, addedColumns: [], widenedColumns: [] });
	await renderDetail();
	const align = findButton("按模板补齐");
	expect(align).toBeDefined();
	await act(async () => align?.click());
	expect(fixture.align).toHaveBeenCalledTimes(1);
	expect(fixture.getTask).toHaveBeenCalledTimes(2);
	expect(host.textContent).toContain("目标表已核对，未新增字段或放宽类型");
	expect(host.textContent).toContain("当前文件未映射模板字段 resp_person");
	expect(findButton("按模板补齐")).toBeUndefined();

	fixture.columns.mockResolvedValue([
		{ name: "id", type: "bigint" },
		{ name: "project_code", type: "text" },
	]);
	const refresh = [...(host.querySelector("header")?.querySelectorAll("button") || [])].find(
		(button) => button.textContent?.replace(/\s/g, "") === "刷新",
	);
	await act(async () => refresh?.click());
	expect(host.textContent).not.toContain("目标表已核对，未新增字段或放宽类型");
	expect(findButton("按模板补齐")).toBeDefined();
});

it("keeps an alignment failure visible and updates to an added-column result on a successful retry", async () => {
	prepareTemplateTask();
	fixture.columns.mockResolvedValue([
		{ name: "id", type: "bigint" },
		{ name: "project_code", type: "text" },
	]);
	fixture.align.mockRejectedValueOnce(new Error("503")).mockResolvedValueOnce({
		taskId: 67,
		tableCreated: false,
		addedColumns: ["resp_person"],
		widenedColumns: [],
	});
	await renderDetail();
	await act(async () => findButton("按模板补齐")?.click());
	expect(host.textContent).toContain("按模板补齐失败，请稍后重试");
	expect(fixture.getTask).toHaveBeenCalledTimes(1);
	await act(async () => findButton("按模板补齐")?.click());
	expect(host.textContent).not.toContain("按模板补齐失败");
	expect(host.textContent).toContain("已按模板补齐目标表结构");
	expect(host.textContent).toContain("新增 1 列");
	// An older metadata cache response cannot reinstate the action after the authoritative result.
	expect(findButton("按模板补齐")).toBeUndefined();
});

it("keeps the action available when the alignment response omits the change result", async () => {
	prepareTemplateTask();
	fixture.columns.mockRejectedValue(new Error("403"));
	fixture.align.mockResolvedValue({ taskId: 67 });
	await renderDetail();
	await act(async () => findButton("按模板补齐")?.click());
	expect(host.textContent).toContain("结果未返回具体的结构变更");
	expect(findButton("按模板补齐")).toBeDefined();
});

it("hides the 接口诊断 tab for non-API tasks and falls back from ?tab=diagnosis to overview", async () => {
	fixture.getTask.mockResolvedValue({
		id: 66,
		name: "数据库接入任务",
		status: "active",
		sourceType: "mysqlreader",
	});
	await renderDetail(["/foundation/data-sources/access/66?tab=diagnosis"]);
	const tabs = [...host.querySelectorAll('[role="tab"]')].map((tab) => tab.textContent);
	expect(tabs).not.toContain("接口诊断");
	expect(host.textContent).toContain("接入配置摘要");
	expect(fixture.diagInfo).not.toHaveBeenCalled();
});

it("exposes per-task 接口诊断 for API tasks, supports ?tab=diagnosis deep-link, loading/retry, and task diagnosis run", async () => {
	fixture.taskId = 88;
	fixture.getTask.mockResolvedValue({
		id: 88,
		name: "自定义合同接口接入",
		status: "active",
		sourceType: "httpreader",
		sourceDataSourceId: "ds-erp-88",
		sourceConfig: {
			resource: {
				path: "/nccloud/api/pim/bi/queryCustomContract",
				method: "POST",
				bodyTemplate: '{"year":2026}',
				recordPath: "data.datas",
				responsePolicy: { successPath: "success", successValue: true },
				landing: { writeMode: "replace_snapshot" },
			},
		},
	});
	let rejectFirstInfo!: (reason?: unknown) => void;
	fixture.diagInfo
		.mockImplementationOnce(
			() =>
				new Promise((_, reject) => {
					rejectFirstInfo = reject;
				}),
		)
		.mockResolvedValueOnce({
			sourceRevision: "c58264b15aaaaaaa",
			buildTimestamp: "20261204100000",
			instanceStartedAt: "2026-12-04T02:00:00Z",
			eventBufferCapacity: 500,
			capabilities: ["connection_diagnosis", "task_diagnosis"],
		});
	fixture.diagnoseTask.mockResolvedValue({
		runId: "run-task-88",
		startedAt: "2026-12-04T02:01:00Z",
		freshLogin: true,
		target: {
			taskId: 88,
			taskName: "自定义合同接口接入",
			dataSourceId: "ds-erp-88",
			authProvider: "jwtLogin",
			isYonbipOpm: true,
			method: "POST",
			resourcePath: "/nccloud/api/pim/bi/queryCustomContract",
		},
		test: { connected: true, httpStatus: 200, sampleCount: 3, elapsedMs: 120 },
		verdict: {
			code: "PASS_ALL_CHECKS",
			level: "success",
			title: "取令牌、业务调用和响应校验均通过",
			owner: "无需处理",
			advice: "已验证可读取数据",
		},
		checks: [{ item: "接口路径", status: "OK", detail: "POST /nccloud/api/pim/bi/queryCustomContract" }],
		steps: [{ name: "业务调用", status: "OK", event: "api_http_call_ok", fields: { req_body_sha8: "44136fa3" } }],
		events: [],
	});
	fixture.diagEvents.mockResolvedValue({
		capacity: 500,
		instanceStartedAt: "2026-12-04T02:00:00Z",
		dataSourceId: "ds-erp-88",
		events: [],
	});

	await renderDetail(["/foundation/data-sources/access/88?tab=diagnosis"]);
	const tabs = [...host.querySelectorAll('[role="tab"]')].map((tab) => tab.textContent);
	expect(tabs).toContain("接口诊断");
	expect(host.textContent).toContain("/nccloud/api/pim/bi/queryCustomContract");
	expect(host.textContent).toContain("正在读取 dts-ingestion 运行版本");
	expect(host.textContent).not.toContain("暂时无法读取 dts-ingestion 诊断版本");

	await act(async () => {
		rejectFirstInfo(new Error("503 service unavailable"));
		await Promise.resolve();
	});
	expect(host.textContent).toContain("暂时无法读取 dts-ingestion 诊断版本");

	await act(async () => findButton("重试")?.click());
	expect(host.textContent).toContain("c58264b15aaa");

	const runButton = host.querySelector('[data-testid="platform-access-task-diagnose-run"]') as HTMLButtonElement;
	expect(runButton).toBeTruthy();
	await act(async () => runButton.click());
	expect(fixture.diagnoseTask).toHaveBeenCalledWith(88, { freshLogin: true });
	expect(fixture.diagEvents).toHaveBeenCalledWith(200, "ds-erp-88");
	expect(host.textContent).toContain("PASS_ALL_CHECKS");
	expect(host.textContent).toContain("44136fa3");
});

it("renders RealtimeSyncControlPanel only for database and kafka tasks and hides it for file and api tasks", async () => {
	fixture.getTask.mockResolvedValue({
		id: 66,
		name: "MySQL 实时同步",
		status: "active",
		sourceType: "mysqlreader",
	});
	await renderDetail();
	expect(host.textContent).toContain("实时同步控制");

	fixture.taskId = 68;
	fixture.getTask.mockResolvedValue({
		id: 68,
		name: "Kafka 实时流",
		status: "active",
		sourceType: "kafka",
	});
	await renderDetail();
	expect(host.textContent).toContain("实时同步控制");

	fixture.taskId = 69;
	fixture.getTask.mockResolvedValue({
		id: 69,
		name: "文件接入",
		status: "active",
		sourceType: "txtfilereader",
	});
	await renderDetail();
	expect(host.textContent).not.toContain("实时同步控制");

	fixture.taskId = 70;
	fixture.getTask.mockResolvedValue({
		id: 70,
		name: "API 接入",
		status: "active",
		sourceType: "httpreader",
	});
	await renderDetail();
	expect(host.textContent).not.toContain("实时同步控制");
});

it("shows the immutable RES revision and verified execution when the task is reopened", async () => {
	fixture.getTask.mockResolvedValue({
		id: 66,
		name: "RES · case_A",
		status: "active",
		sourceType: "txtfilereader",
		sourceConfig: {
			_fileType: "res",
			_originalName: "case_A.res",
			_fileLanding: { targetTable: "public.ods_wind_res_series", loadMode: "append" },
			_resCase: {
				caseKey: "case_A",
				revisionId: "revision-1",
				coverage: { startTimeS: "50.0", endTimeS: "650.0", expectedRows: 6001 },
			},
		},
	});
	fixture.latest.mockResolvedValue({ ...preparing, status: "SUCCESS", rowsWritten: 6001 });
	await renderDetail();
	expect(host.textContent).toContain("revision-1");
	expect(host.textContent).toContain("#233 · 已核验入库");
	expect(host.querySelector<HTMLButtonElement>('[data-testid="platform-access-execute"]')?.disabled).toBe(true);
});

it("lets a registered RES draft execute directly when reopened", async () => {
	fixture.getTask.mockResolvedValue({
		id: 66,
		name: "RES · case_A",
		status: "draft",
		sourceType: "txtfilereader",
		sourceConfig: {
			_fileType: "res",
			_fileId: "file-66",
			_fileLanding: { mode: "RES_APPEND", targetTable: "public.ods_wind_res_series" },
			_resCase: {
				caseKey: "case_A",
				revisionId: "revision-1",
				coverage: { startTimeS: "50.0", endTimeS: "650.0", expectedRows: 6001 },
			},
		},
	});
	fixture.getRevisions.mockResolvedValue([{ revisionNumber: 1, revisionState: "DRAFT" }]);
	fixture.latest.mockResolvedValue(null);
	await renderDetail();
	expect(host.textContent).toContain("无需重新上传");
	expect(host.textContent).not.toMatch(/存储审批|继续准入/);
	expect(host.querySelector<HTMLButtonElement>('[data-testid="platform-access-execute"]')?.disabled).toBe(false);
});
