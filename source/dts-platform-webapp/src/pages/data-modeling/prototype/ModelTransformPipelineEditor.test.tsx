// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
	apiPost: vi.fn(),
	apiGet: vi.fn(),
}));

vi.mock("@/api/apiClient", () => ({
	default: {
		post: mocks.apiPost,
		get: mocks.apiGet,
	},
}));

vi.mock("./ModelNodePreviewPanel", () => ({
	ModelNodePreviewPanel: () => <div data-testid="node-preview-stub" />,
}));

vi.mock("./ModelTransformPipelineNodeFields", () => ({
	ModelTransformPipelineNodeFields: () => <div data-testid="node-fields-stub" />,
}));

import { ModelTransformPipelineEditor } from "./ModelTransformPipelineEditor";
import {
	executePipelineOrchestration,
	extractBulkLoadTaskDefaults,
	isAdmittedBulkLoadTask,
	isMultiStageOrchestration,
	orchestrationStarterPipeline,
	pipelineIssue,
	type PipelineOrchestrationExecuteResult,
	type TransformPipeline,
} from "./services/modelTransformPipeline";
import type { IngestionTaskDTO } from "@/api/ingestion";
import type { ModelSpecDraft, ModelWorkbenchContext } from "./services/modelWorkbenchService";

let container: HTMLDivElement;
let root: Root;

const flush = async () => {
	await act(async () => {
		await Promise.resolve();
		await Promise.resolve();
	});
};

const samplePipeline: TransformPipeline = {
	version: 1,
	output: "publish_dwd",
	outputs: ["publish_dwd"],
	nodes: [
		{
			id: "ingest_orders",
			kind: "BULK_LOAD",
			inputs: [],
			config: {
				ingestionTaskId: "ing_task_01",
				targetSchema: "ods",
				targetTable: "ods_orders_raw",
				loadMode: "INCREMENTAL",
			},
		},
		{
			id: "filter_valid",
			kind: "QUERY",
			inputs: ["ingest_orders"],
			config: {
				sql: "SELECT id, amount FROM ods.ods_orders_raw WHERE amount > 0",
			},
		},
		{
			id: "score_orders",
			kind: "SCRIPT",
			inputs: ["filter_valid"],
			config: {
				scriptId: "11111111-1111-1111-1111-111111111111",
				versionNo: 2,
				scriptType: "PYTHON",
				timeoutSeconds: 45,
			},
		},
		{
			id: "publish_dwd",
			kind: "TARGET",
			inputs: ["score_orders"],
			config: {
				targetSchema: "dwd",
				targetTable: "dwd_scored_orders",
				fields: ["id", "amount"],
			},
		},
	],
};

const makeDraft = (): ModelSpecDraft =>
	({
		base: {
			id: "spec-100",
			revision: 4,
			checksum: "chk-v4",
			fields: [
				{ name: "id", dataType: "BIGINT", nullable: false, role: "KEY" },
				{ name: "amount", dataType: "DECIMAL", nullable: true, role: "MEASURE" },
			],
		},
		physicalName: "dwd_scored_orders",
		fields: [
			{ name: "id", dataType: "BIGINT", nullable: false, role: "KEY" },
			{ name: "amount", dataType: "DECIMAL", nullable: true, role: "MEASURE" },
		],
		pipeline: samplePipeline,
	}) as unknown as ModelSpecDraft;

const makeContext = (): ModelWorkbenchContext =>
	({
		implementationCapabilities: {
			settingKeys: ["pipeline"],
		},
	}) as unknown as ModelWorkbenchContext;

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	vi.clearAllMocks();
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	vi.useRealTimers();
});

const findButton = (label: string) =>
	[...container.querySelectorAll("button")].find((button) => button.textContent?.trim() === label);

const renderEditor = (draft: ModelSpecDraft = makeDraft()) =>
	act(async () =>
		root.render(
			<ModelTransformPipelineEditor
				draft={draft}
				context={makeContext()}
				sources={[]}
				inputCount={1}
				sourceLoading={false}
				sourceError=""
				onRefreshSources={vi.fn()}
				onChange={vi.fn()}
				onRestore={vi.fn()}
				renderBaseline={() => null}
			/>,
		),
	);

const orchestrationRunId = "11111111-2222-3333-4444-555555555555";

describe("executePipelineOrchestration service (GAP-12)", () => {
	it("posts to /orchestrate/execute with dryRun defaulting to true and supports live options", async () => {
		mocks.apiPost.mockResolvedValue({ modelSpecId: "spec-100" });

		await executePipelineOrchestration("spec-100", samplePipeline);
		expect(mocks.apiPost).toHaveBeenNthCalledWith(
			1,
			expect.objectContaining({
				url: "/modeling/model-specs/spec-100/implementation/pipeline/orchestrate/execute",
				data: expect.objectContaining({
					pipeline: samplePipeline,
					dryRun: true,
				}),
			}),
		);

		await executePipelineOrchestration("spec-100", samplePipeline, {
			dryRun: false,
			maxPreviewRows: 25,
			modelRevision: 4,
			modelChecksum: "chk-v4",
		});
		expect(mocks.apiPost).toHaveBeenNthCalledWith(
			2,
			expect.objectContaining({
				url: "/modeling/model-specs/spec-100/implementation/pipeline/orchestrate/execute",
				data: {
					modelRevision: 4,
					modelChecksum: "chk-v4",
					pipeline: samplePipeline,
					dryRun: false,
					maxPreviewRows: 25,
				},
			}),
		);
	});
});

describe("ModelTransformPipelineEditor 执行编排 action (GAP-12)", () => {
	it("executes dry-run immediately and requires confirmation for live execution displaying stage results", async () => {
		const dryRunResponse: PipelineOrchestrationExecuteResult = {
			modelSpecId: "spec-100",
			modelRevision: 4,
			modelChecksum: "chk-v4",
			execution: {
				schemaVersion: 1,
				dryRun: true,
				overallStatus: "DRY_RUN",
				plan: { schemaVersion: 1, sharedStagingCtes: [], targetArtifacts: [], stages: [] },
				stages: [
					{
						stageId: "ingest_orders",
						stageKind: "BULK_LOAD_REF",
						upstreamStageIds: [],
						status: "DRY_RUN",
						summary: "批量加载预演通过",
						outputFields: [],
						bulkLoadPlan: {
							ingestionTaskId: "ing_task_01",
							targetSchema: "ods",
							targetTable: "ods_orders_raw",
							loadMode: "INCREMENTAL",
							qualifiedTarget: "ods.ods_orders_raw",
							targetValid: true,
						},
					},
				],
			},
		};

		const liveResponse: PipelineOrchestrationExecuteResult = {
			modelSpecId: "spec-100",
			modelRevision: 4,
			modelChecksum: "chk-v4",
			execution: {
				schemaVersion: 1,
				dryRun: false,
				runId: orchestrationRunId,
				overallStatus: "PARTIAL",
				plan: { schemaVersion: 1, sharedStagingCtes: [], targetArtifacts: [], stages: [] },
				stages: [
					{
						stageId: "filter_valid",
						stageKind: "SQL_MODEL",
						upstreamStageIds: ["ingest_orders"],
						status: "SUCCESS",
						summary: "SQL 阶段受控只读执行完成，返回 12 行预览",
						outputFields: ["id", "amount"],
						previewRowCount: 12,
						previewRows: [],
					},
					{
						stageId: "score_orders",
						stageKind: "SCRIPT_REF",
						upstreamStageIds: ["filter_valid"],
						status: "SUCCESS",
						summary: "脚本阶段沙箱执行成功",
						outputFields: [],
						scriptExecution: {
							scriptId: "11111111-1111-1111-1111-111111111111",
							versionNo: 2,
							scriptType: "PYTHON",
							runId: "22222222-2222-2222-2222-222222222222",
							executionId: "exec_001",
							runStatus: "SUCCESS",
							isolationMode: "RESTRICTED_SUBPROCESS_RLIMIT",
							exitCode: 0,
						},
					},
					{
						stageId: "publish_dwd",
						stageKind: "SQL_MODEL",
						upstreamStageIds: ["score_orders"],
						status: "FAILED",
						summary: "SQL 阶段执行失败",
						outputFields: ["id", "amount"],
						errorMessage: "relation dwd.dwd_scored_orders does not exist",
					},
				],
			},
		};

		mocks.apiPost.mockResolvedValueOnce(dryRunResponse).mockResolvedValueOnce(liveResponse);

		await renderEditor();
		await flush();

		const executeBtn = findButton("执行编排");
		expect(executeBtn).toBeDefined();

		// 1) Default dry-run executes directly
		await act(async () => {
			executeBtn?.click();
		});
		await flush();

		expect(mocks.apiPost).toHaveBeenCalledTimes(1);
		expect(mocks.apiPost).toHaveBeenLastCalledWith(
			expect.objectContaining({
				url: "/modeling/model-specs/spec-100/implementation/pipeline/orchestrate/execute",
				data: expect.objectContaining({ dryRun: true, modelRevision: 4, modelChecksum: "chk-v4" }),
			}),
		);
		expect(container.textContent).toContain("DRY_RUN");
		expect(container.textContent).toContain("ingest_orders");
		expect(container.textContent).toContain("ods.ods_orders_raw");

		// 2) Uncheck Dry-Run -> clicking 执行编排 asks for confirmation before firing
		const dryRunCheckbox = container.querySelector('input[type="checkbox"]') as HTMLInputElement;
		expect(dryRunCheckbox.checked).toBe(true);
		await act(async () => {
			dryRunCheckbox.click();
		});
		expect(dryRunCheckbox.checked).toBe(false);

		await act(async () => {
			findButton("执行编排")?.click();
		});
		await flush();

		expect(mocks.apiPost).toHaveBeenCalledTimes(1);
		const confirmBtn = findButton("确认真实执行");
		expect(confirmBtn).toBeDefined();

		// 3) Confirm live execution -> calls execute with dryRun=false and renders stage metrics & errors
		await act(async () => {
			confirmBtn?.click();
		});
		await flush();

		expect(mocks.apiPost).toHaveBeenCalledTimes(2);
		expect(mocks.apiPost).toHaveBeenLastCalledWith(
			expect.objectContaining({
				url: "/modeling/model-specs/spec-100/implementation/pipeline/orchestrate/execute",
				data: expect.objectContaining({ dryRun: false, maxPreviewRows: 50 }),
			}),
		);
		expect(container.textContent).toContain("部分失败");
		expect(container.textContent).toContain(orchestrationRunId);
		expect(mocks.apiGet).not.toHaveBeenCalled();
		expect(container.textContent).toContain("filter_valid");
		expect(container.textContent).toContain("SQL_MODEL");
		expect(container.textContent).toContain("12");
		expect(container.textContent).toContain("score_orders");
		expect(container.textContent).toContain("SCRIPT_REF");
		expect(container.textContent).toContain("22222222-2222-2222-2222-222222222222");
		expect(container.textContent).toContain("RESTRICTED_SUBPROCESS_RLIMIT");
		expect(container.textContent).toContain("publish_dwd");
		expect(container.textContent).toContain("relation dwd.dwd_scored_orders does not exist");
	});

	it("只轮询真实运行，保留错误前的状态并能查询同一运行直到结束", async () => {
		vi.useFakeTimers();
		const stage = {
			stageId: "ingest_orders",
			stageKind: "BULK_LOAD_REF" as const,
			upstreamStageIds: [],
			outputFields: [],
		};
		const response = (overallStatus: string, stageStatus?: string): PipelineOrchestrationExecuteResult => ({
			modelSpecId: "spec-100",
			modelRevision: 4,
			modelChecksum: "chk-v4",
			execution: {
				schemaVersion: 1,
				dryRun: false,
				runId: orchestrationRunId,
				overallStatus,
				plan: { schemaVersion: 1, sharedStagingCtes: [], targetArtifacts: [], stages: [stage] },
				stages: stageStatus
					? [
							{
								...stage,
								status: stageStatus,
								bulkLoadPlan: {
									ingestionTaskId: "load_orders",
									targetSchema: "ods",
									targetTable: "orders",
									loadMode: "FULL",
									qualifiedTarget: "ods.orders",
									targetValid: true,
									runId: 123,
								},
							},
						]
					: [],
			},
		});
		mocks.apiPost.mockResolvedValueOnce(response("PENDING"));
		mocks.apiGet
			.mockResolvedValueOnce(response("WAITING", "WAITING"))
			.mockRejectedValueOnce(new Error("请求超时"))
			.mockResolvedValueOnce(response("SUCCESS", "SUCCESS"));
		await renderEditor();
		await act(async () => (container.querySelector('input[type="checkbox"]') as HTMLInputElement).click());
		await act(async () => findButton("执行编排")?.click());
		await act(async () => findButton("确认真实执行")?.click());

		expect(container.textContent).toContain(orchestrationRunId);
		expect(container.textContent).toContain("ingest_orders");
		expect(container.textContent).toContain("已处理 0 / 1");
		expect(findButton("执行编排")?.disabled).toBe(true);

		await act(async () => vi.advanceTimersByTimeAsync(1500));
		expect(mocks.apiGet).toHaveBeenCalledWith(
			expect.objectContaining({
				url: `/modeling/model-specs/spec-100/implementation/pipeline/orchestrate/runs/${orchestrationRunId}`,
				signal: expect.any(AbortSignal),
			}),
		);
		expect(container.textContent).toContain("等待任务完成");
		expect(container.textContent).toContain("加载任务运行编号 123");

		// A draft edit must not discard a submitted run for the same model.
		await renderEditor({ ...makeDraft(), pipeline: { ...samplePipeline, outputs: ["publish_dwd", "preview"] } });
		expect(container.textContent).toContain("本次运行对应模型版本 4");
		await act(async () => vi.advanceTimersByTimeAsync(1500));
		expect(container.textContent).toContain("运行状态跟踪已暂停");
		expect(container.textContent).toContain("请求超时");
		expect(container.textContent).toContain(orchestrationRunId);
		await act(async () => vi.advanceTimersByTimeAsync(10000));
		expect(mocks.apiGet).toHaveBeenCalledTimes(2);

		await act(async () => findButton("重新查询运行状态")?.click());
		await act(async () => vi.advanceTimersByTimeAsync(1500));
		expect(mocks.apiGet).toHaveBeenCalledTimes(3);
		expect(mocks.apiPost).toHaveBeenCalledTimes(1);
		expect(container.textContent).toContain("编排运行状态：成功");
		expect(container.textContent).toContain("已处理 1 / 1");
		expect(findButton("执行编排")?.disabled).toBe(false);
		await act(async () => vi.advanceTimersByTimeAsync(10000));
		expect(mocks.apiGet).toHaveBeenCalledTimes(3);
	});

	it("即时完成的只读查询显示预览结果，无须运行编号或轮询", async () => {
		mocks.apiPost.mockResolvedValueOnce({
			modelSpecId: "spec-100",
			modelRevision: 4,
			modelChecksum: "chk-v4",
			execution: {
				schemaVersion: 1,
				dryRun: false,
				overallStatus: "PREVIEWED",
				plan: { schemaVersion: 1, sharedStagingCtes: [], targetArtifacts: [], stages: [] },
				stages: [
					{
						stageId: "filter_valid",
						stageKind: "SQL_MODEL",
						upstreamStageIds: [],
						outputFields: ["id"],
						status: "PREVIEWED",
						previewRowCount: 12,
					},
				],
			},
		} satisfies PipelineOrchestrationExecuteResult);
		await renderEditor();
		await act(async () => (container.querySelector('input[type="checkbox"]') as HTMLInputElement).click());
		await act(async () => findButton("执行编排")?.click());
		await act(async () => findButton("确认真实执行")?.click());

		expect(container.textContent).toContain("编排执行结果：预览完成");
		expect(container.textContent).toContain("返回预览行数：12");
		expect(container.textContent).not.toContain("编排运行编号");
		expect(mocks.apiGet).not.toHaveBeenCalled();
	});
});

describe("T027 + T028: 编排对齐、State-Pull 下拉选择与 targetWrites 展示", () => {
	it("aligns isMultiStageOrchestration with backend ModelTransformPipeline.isOrchestrationPipeline", () => {
		const plainSingleSql: TransformPipeline = {
			version: 1,
			output: "out",
			nodes: [
				{ id: "src", kind: "SOURCE", inputs: [], config: { inputIndex: 0, fields: [] } },
				{ id: "out", kind: "TARGET", inputs: ["src"], config: { fields: ["id"] } },
			],
		};
		expect(isMultiStageOrchestration(plainSingleSql)).toBe(false);

		expect(
			isMultiStageOrchestration({
				version: 1,
				output: "out",
				outputs: [],
				nodes: plainSingleSql.nodes,
			}),
		).toBe(true);

		expect(
			isMultiStageOrchestration({
				version: 1,
				output: "out",
				nodes: [
					{ id: "q1", kind: "QUERY", inputs: [], config: { sql: "SELECT 1 AS id" } },
					{ id: "out", kind: "TARGET", inputs: ["q1"], config: { fields: ["id"] } },
				],
			}),
		).toBe(true);

		expect(
			isMultiStageOrchestration({
				version: 1,
				output: "out",
				nodes: [
					{ id: "src", kind: "SOURCE", inputs: [], config: { inputIndex: 0, fields: [] } },
					{
						id: "out",
						kind: "TARGET",
						inputs: ["src"],
						config: { fields: ["id"], targetSchema: "dwd", targetTable: "dwd_orders" },
					},
				],
			}),
		).toBe(true);
	});

	it("extracts admitted BULK_LOAD task defaults and source identification badge", () => {
		const admitted: IngestionTaskDTO = {
			id: 17,
			name: "crm_orders_sync",
			sourceType: "mysqlreader",
			sourceConfig: {},
			sourceDataSourceName: "CRM 主库",
			sourceDataSourceType: "MYSQL",
			sourceConnectorKey: "jdbc-mysql",
			destinationConfig: { schemaName: "ods", targetTable: "ods_crm_orders" },
			syncMode: "FULL",
			revisionState: "ACTIVE",
			effectiveConfigChecksum: "chk-1",
		};
		expect(isAdmittedBulkLoadTask(admitted)).toBe(true);
		expect(
			isAdmittedBulkLoadTask({
				...admitted,
				id: 18,
				revisionState: "DRAFT",
				effectiveConfigChecksum: undefined,
			}),
		).toBe(false);
		expect(extractBulkLoadTaskDefaults(admitted)).toEqual({
			targetSchema: "ods",
			targetTable: "ods_crm_orders",
			sourceBadge: "CRM 主库 (MYSQL)",
			loadMode: "FULL",
		});
	});

	it("lazy-loads SCRIPT assets without SPARK, avoids script_1 default, and preserves TARGET input on add", async () => {
		const onChange = vi.fn();
		const scriptUuid = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
		mocks.apiGet.mockImplementation(async ({ url }: { url: string }) => {
			if (url === "/development/scripts") {
				return [
					{ id: scriptUuid, name: "orders_py", scriptType: "PYTHON", status: "READY", latestVersionNo: 3, enabled: true },
					{ id: "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb", name: "legacy_spark", scriptType: "SPARK", status: "READY", latestVersionNo: 1, enabled: true },
				];
			}
			if (url.endsWith("/versions")) {
				return [{ id: "ver-3", scriptId: scriptUuid, versionNo: 3, status: "READY", content: "print(1)" }];
			}
			return [];
		});

		await act(async () =>
			root.render(
				<ModelTransformPipelineEditor
					draft={makeDraft()}
					context={makeContext()}
					sources={[]}
					inputCount={1}
					sourceLoading={false}
					sourceError=""
					onRefreshSources={vi.fn()}
					onChange={onChange}
					onRestore={vi.fn()}
					renderBaseline={() => null}
				/>,
			),
		);
		await flush();
		expect(mocks.apiGet).not.toHaveBeenCalled();

		// Select existing SCRIPT node -> lazy-loads /development/scripts and filters SPARK
		const scriptBtn = [...container.querySelectorAll("aside button")].find((b) =>
			b.textContent?.includes("score_orders"),
		) as HTMLButtonElement;
		await act(async () => {
			scriptBtn.click();
		});
		await flush();

		expect(mocks.apiGet).toHaveBeenCalledWith(expect.objectContaining({ url: "/development/scripts" }));
		const scriptSelect = container.querySelector('select[aria-label="选择脚本资产"]') as HTMLSelectElement;
		expect(scriptSelect).not.toBeNull();
		expect([...scriptSelect.options].map((o) => o.textContent).join(" ")).toContain("orders_py");
		expect([...scriptSelect.options].map((o) => o.textContent).join(" ")).not.toContain("legacy_spark");

		const typeSelect = container.querySelector('select[aria-label="脚本语言"]') as HTMLSelectElement;
		expect([...typeSelect.options].map((o) => o.value)).not.toContain("SPARK");

		// Select loaded PYTHON script -> populates scriptId, scriptType, versionNo
		await act(async () => {
			scriptSelect.value = scriptUuid;
			scriptSelect.dispatchEvent(new Event("change", { bubbles: true }));
		});
		expect(onChange).toHaveBeenLastCalledWith(
			expect.objectContaining({
				pipeline: expect.objectContaining({
					nodes: expect.arrayContaining([
						expect.objectContaining({
							id: "score_orders",
							config: expect.objectContaining({ scriptId: scriptUuid, scriptType: "PYTHON", versionNo: 3 }),
						}),
					]),
				}),
			}),
		);

		// Adding a new SCRIPT node does NOT emit invalid "script_N" and does NOT rewire TARGET away from its parent
		const addKindSelect = container.querySelector("aside select") as HTMLSelectElement;
		await act(async () => {
			addKindSelect.value = "SCRIPT";
			addKindSelect.dispatchEvent(new Event("change", { bubbles: true }));
		});
		await act(async () => {
			findButton("添加步骤")?.click();
		});
		const lastDraft = onChange.mock.lastCall?.[0] as ModelSpecDraft;
		const addedScript = lastDraft.pipeline?.nodes.find((n) => n.id === "step_1");
		expect(addedScript?.config.scriptId).toBe(scriptUuid);
		expect(addedScript?.config.scriptId).not.toMatch(/^script_/);
		const targetNode = lastDraft.pipeline?.nodes.find((n) => n.id === "publish_dwd");
		expect(targetNode?.inputs).toEqual(["score_orders"]);
	});

	it("lazy-loads admitted BULK_LOAD tasks, shows 来源库标识 badge, and auto-fills schema/table", async () => {
		const onChange = vi.fn();
		mocks.apiGet.mockResolvedValue({
			content: [
				{
					id: 17,
					name: "erp_orders",
					sourceType: "mysqlreader",
					sourceConfig: {},
					sourceDataSourceName: "ERP 业务库",
					sourceDataSourceType: "MYSQL",
					sourceConnectorKey: "jdbc-mysql",
					destinationConfig: { schemaName: "ods", targetTable: "ods_erp_orders" },
					syncMode: "INCREMENTAL",
					revisionState: "ACTIVE",
					effectiveConfigChecksum: "chk-17",
				},
				{
					id: 18,
					name: "unadmitted_draft",
					sourceType: "mysqlreader",
					sourceConfig: {},
					syncMode: "FULL",
					revisionState: "DRAFT",
				},
			],
		});

		await act(async () =>
			root.render(
				<ModelTransformPipelineEditor
					draft={makeDraft()}
					context={makeContext()}
					sources={[]}
					inputCount={1}
					sourceLoading={false}
					sourceError=""
					onRefreshSources={vi.fn()}
					onChange={onChange}
					onRestore={vi.fn()}
					renderBaseline={() => null}
				/>,
			),
		);
		await flush();

		const bulkBtn = [...container.querySelectorAll("aside button")].find((b) =>
			b.textContent?.includes("ingest_orders"),
		) as HTMLButtonElement;
		await act(async () => {
			bulkBtn.click();
		});
		await flush();

		expect(mocks.apiGet).toHaveBeenCalledWith(
			expect.objectContaining({
				url: "/ingestion/tasks/list",
				params: { status: "active", page: 0, size: 200 },
			}),
		);
		const bulkSelect = container.querySelector('select[aria-label="选择已准入接入任务"]') as HTMLSelectElement;
		expect(bulkSelect).not.toBeNull();
		const optionText = [...bulkSelect.options].map((o) => o.textContent).join(" ");
		expect(optionText).toContain("erp_orders");
		expect(optionText).toContain("ERP 业务库 (MYSQL)");
		expect(optionText).not.toContain("unadmitted_draft");

		await act(async () => {
			bulkSelect.value = "17";
			bulkSelect.dispatchEvent(new Event("change", { bubbles: true }));
		});
		expect(onChange).toHaveBeenLastCalledWith(
			expect.objectContaining({
				pipeline: expect.objectContaining({
					nodes: expect.arrayContaining([
						expect.objectContaining({
							id: "ingest_orders",
							config: expect.objectContaining({
								ingestionTaskId: "17",
								targetSchema: "ods",
								targetTable: "ods_erp_orders",
								loadMode: "INCREMENTAL",
							}),
						}),
					]),
				}),
			}),
		);
	});

	it("renders targetWrites asset ID, target table name, and rowsWritten in orchestration results", async () => {
		const targetDatasetId = "99999999-9999-9999-9999-999999999999";
		mocks.apiPost.mockResolvedValueOnce({
			modelSpecId: "spec-100",
			modelRevision: 4,
			modelChecksum: "chk-v4",
			execution: {
				schemaVersion: 1,
				dryRun: false,
				overallStatus: "SUCCESS",
				plan: {
					schemaVersion: 1,
					sharedStagingCtes: [],
					targetArtifacts: [
						{
							targetNodeId: "publish_dwd",
							targetName: "dwd.dwd_scored_orders",
							fields: ["id", "amount"],
							sql: "select id, amount from ...",
						},
					],
					stages: [
						{
							stageId: "publish_dwd",
							stageKind: "SQL_MODEL",
							upstreamStageIds: [],
							outputFields: ["id", "amount"],
						},
					],
				},
				stages: [
					{
						stageId: "publish_dwd",
						stageKind: "SQL_MODEL",
						upstreamStageIds: [],
						status: "SUCCESS",
						summary: "数据已写入目标表",
						outputFields: ["id", "amount"],
						targetWrites: [{ datasetId: targetDatasetId, rowsWritten: 42 }],
					},
				],
			},
		} satisfies PipelineOrchestrationExecuteResult);

		await renderEditor();
		await act(async () => (container.querySelector('input[type="checkbox"]') as HTMLInputElement).click());
		await act(async () => findButton("执行编排")?.click());
		await act(async () => findButton("确认真实执行")?.click());
		await flush();

		expect(container.textContent).toContain("目标写入");
		expect(container.textContent).toContain("dwd.dwd_scored_orders");
		expect(container.textContent).toContain(targetDatasetId);
		expect(container.textContent).toContain("写入 42 行");
	});

	it("renders source-free orchestration UI cleanly with inline exit confirmation, QUERY field fill, and Dry-Run pill", async () => {
		const onChange = vi.fn();
		const onRestore = vi.fn();
		const starter = orchestrationStarterPipeline(makeDraft());
		const sourceFreeDraft: ModelSpecDraft = {
			...makeDraft(),
			implementationInputMode: "GENERATED",
			generationStrategyType: "PIPELINE_ORCHESTRATION",
			pipeline: starter,
		};

		await act(async () =>
			root.render(
				<ModelTransformPipelineEditor
					draft={sourceFreeDraft}
					context={makeContext()}
					sources={[]}
					inputCount={0}
					sourceLoading={false}
					sourceError=""
					onRefreshSources={vi.fn()}
					onChange={onChange}
					onRestore={onRestore}
					renderBaseline={() => null}
				/>,
			),
		);
		await flush();

		// Dry-Run uses dedicated pill class instead of stacked block label
		expect(container.querySelector("label.dmx-pipeline__dry-run")).not.toBeNull();
		// ModelNodePreviewPanel is replaced by source-free guidance note
		expect(container.querySelector('[data-testid="node-preview-stub"]')).toBeNull();
		expect(container.textContent).toContain("无绑定源独立编排");
		// SOURCE step type is hidden when no bound source exists
		const addKindSelect = container.querySelector("aside select") as HTMLSelectElement;
		expect([...addKindSelect.options].map((o) => o.value)).not.toContain("SOURCE");

		// Select query_1 -> exposes QUERY declared output fields editor
		const queryBtn = [...container.querySelectorAll("aside button")].find((b) =>
			b.textContent?.includes("query_1"),
		) as HTMLButtonElement;
		await act(async () => queryBtn.click());
		expect(findButton("按模型字段填充")).toBeDefined();
		expect(findButton("添加输出字段")).toBeDefined();

		// Clicking exit button shows inline confirmation instead of being permanently disabled
		const exitBtn = findButton("退出多步骤编排");
		expect(exitBtn).toBeDefined();
		expect(exitBtn?.disabled).toBe(false);
		await act(async () => exitBtn?.click());
		expect(onRestore).not.toHaveBeenCalled();
		const confirmExit = findButton("确认返回基础配置");
		expect(confirmExit).toBeDefined();
		await act(async () => confirmExit?.click());
		expect(onRestore).toHaveBeenCalledTimes(1);
	});

	it("reports empty upstream input slot clearly instead of claiming a removed node", () => {
		const draftWithBlankInput: ModelSpecDraft = {
			...makeDraft(),
			pipeline: {
				version: 1,
				output: "target",
				nodes: [
					{ id: "query_1", kind: "QUERY", inputs: [], config: { sql: "SELECT 1 AS id" } },
					{ id: "join_1", kind: "JOIN", inputs: ["query_1", ""], config: { type: "LEFT", conditions: [], fields: [] } },
					{ id: "target", kind: "TARGET", inputs: ["join_1"], config: { fields: ["id"] } },
				],
			},
		};
		expect(pipelineIssue(draftWithBlankInput)).toContain("尚未选择上游输入");
	});
});
