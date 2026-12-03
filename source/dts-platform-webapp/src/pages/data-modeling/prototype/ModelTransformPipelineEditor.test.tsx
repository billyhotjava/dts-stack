// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
	apiPost: vi.fn(),
}));

vi.mock("@/api/apiClient", () => ({
	default: {
		post: mocks.apiPost,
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
	type PipelineOrchestrationExecuteResult,
	type TransformPipeline,
} from "./services/modelTransformPipeline";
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
});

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
					onChange={vi.fn()}
					onRestore={vi.fn()}
					renderBaseline={() => null}
				/>,
			),
		);
		await flush();

		const findButton = (label: string) =>
			[...container.querySelectorAll("button")].find((btn) => btn.textContent?.trim() === label);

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
		expect(container.textContent).toContain("PARTIAL");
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
});
