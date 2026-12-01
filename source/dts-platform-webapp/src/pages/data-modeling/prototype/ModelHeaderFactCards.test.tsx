// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelHeaderFactCards } from "./ModelHeaderFactCards";

const api = vi.hoisted(() => ({
	scopes: vi.fn(),
	facts: vi.fn(),
	summaries: vi.fn(),
}));
vi.mock("@/api/modelModuleFactsApi", () => ({
	getModelFactScopes: api.scopes,
	getModelModuleFacts: api.facts,
}));
vi.mock("@/api/modelDeliveryStatusApi", () => ({
	getModelWorkbenchSummaries: api.summaries,
}));

let root: Root;
let container: HTMLDivElement;

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
	api.scopes.mockReset();
	api.facts.mockReset();
	api.summaries.mockReset();
	api.summaries.mockResolvedValue([]);
});

afterEach(() => {
	act(() => root.unmount());
	container.remove();
});

const model = {
	id: "model-1",
	name: "订单明细",
	revision: 2,
	checksum: "abc123456789",
	status: "DRAFT",
} as ModelSpecView;

it("renders the five version/status fact cards consistent with module facts and backend 4-state summary", async () => {
	api.scopes.mockResolvedValue([{ environment: "dev", executionTargetKey: "pg" }]);
	api.facts.mockResolvedValue({
		scope: {
			environment: "dev",
			executionTargetKey: "pg",
			model: { modelId: "model-1", revision: 2, checksum: "abc123456789" },
		},
		observedAt: "2026-11-18T02:00:00Z",
		implementation: {
			referenceStatus: "AVAILABLE",
			value: { reference: { implementationId: "impl-1", revision: 1 } },
		},
		structure: {
			referenceStatus: "AVAILABLE",
			value: {
				verified: true,
				relationExists: true,
				matchesRequestedDefinition: true,
				model: { modelId: "model-1", revision: 2, checksum: "abc123456789" },
				physicalTarget: { schemaName: "dwd", identifier: "dwd_order_detail" },
			},
		},
		jobs: {
			referenceStatus: "AVAILABLE",
			value: {
				content: [{ bindingId: "b1", jobRevision: 1, deploymentStatus: "DEPLOYED", paused: false }],
			},
		},
		runs: {
			referenceStatus: "AVAILABLE",
			value: {
				content: [{ pipelineRunId: "r1", status: "SUCCEEDED", createdAt: "2026-11-18T01:30:00Z", mode: "INITIALIZE" }],
			},
		},
		lastCommittedRun: { referenceStatus: "AVAILABLE", value: null },
	});
	api.summaries.mockResolvedValue([
		{
			modelSpecId: "model-1",
			modelRevision: 2,
			modelChecksum: "abc123456789",
			readState: "OK",
			reasonCode: null,
			build: null,
			publishedReadState: "OK",
			published: {
				releaseId: "rel-1",
				modelRevision: 2,
				environment: "prod",
				publishedAt: "2026-11-18T01:40:00Z",
			},
			waitingFor: [],
			progress: {
				state: "READY",
				reasonCode: "READY",
				message: "构建完成",
				taskId: null,
				executionId: null,
				upstreams: [],
				observedAt: null,
			},
		},
	]);

	await act(async () => {
		root.render(<ModelHeaderFactCards model={model} dirty={false} />);
	});
	await act(async () => {
		await Promise.resolve();
	});

	expect(container.querySelectorAll(".dmx-header-fact-card")).toHaveLength(5);
	expect(container.textContent).toContain("设计版本");
	expect(container.textContent).toContain("V2 · 已保存");
	expect(container.textContent).toContain("已部署结构");
	expect(container.textContent).toContain("已建表 · 与当前设计一致");
	expect(container.textContent).toContain("已发布版本");
	expect(container.textContent).toContain("V2 · 生产环境");
	expect(container.textContent).toContain("最近运行");
	expect(container.textContent).toContain("已启用");
	expect(container.textContent).toContain("资产与消费状态");
	expect(container.textContent).toContain("已发布 · 可消费");
	expect(container.textContent).toContain("dwd.dwd_order_detail");
});

it("displays explicit read failure instead of fabricating readiness when fact and summary queries fail", async () => {
	api.scopes.mockRejectedValue(new Error("network failure"));
	api.summaries.mockRejectedValue(new Error("summary failure"));

	await act(async () => {
		root.render(<ModelHeaderFactCards model={model} dirty />);
	});
	await act(async () => {
		await Promise.resolve();
	});

	expect(container.textContent).toContain("V2 · 草稿 · 未保存");
	expect(container.textContent).toContain("读取失败");
	expect(container.textContent).not.toContain("已建表");
	expect(container.textContent).not.toContain("可消费");
});

it("shows the verified version and unpublished lag when observed table belongs to an earlier revision", async () => {
	api.scopes.mockResolvedValue([{ environment: "dev", executionTargetKey: "pg" }]);
	api.facts.mockResolvedValue({
		structure: {
			referenceStatus: "KNOWN",
			value: {
				verified: true,
				relationExists: true,
				matchesRequestedDefinition: false,
				model: { modelSpecId: model.id, revision: 1, checksum: "deployed" },
				implementation: { id: "impl-1", revision: 3, checksum: "deployed-sql" },
			},
		},
		implementation: { referenceStatus: "UNKNOWN", value: null },
		jobs: { referenceStatus: "KNOWN", value: null },
		runs: { referenceStatus: "KNOWN", value: null },
		lastCommittedRun: { referenceStatus: "KNOWN", value: null },
	});
	api.summaries.mockResolvedValue([
		{
			modelSpecId: model.id,
			modelRevision: 2,
			modelChecksum: "abc123456789",
			readState: "OK",
			reasonCode: null,
			build: null,
			publishedReadState: "OK",
			published: { releaseId: "rel-0", modelRevision: 1, environment: "prod", publishedAt: "2026-11-10T01:00:00Z" },
			waitingFor: [],
			progress: {
				state: "NOT_READY",
				reasonCode: "MODEL_BUILD_REQUIRED",
				message: "V2 待构建（线上表 V1 生效中）",
				taskId: null,
				executionId: null,
				upstreams: [],
				observedAt: null,
			},
		},
	]);

	await act(async () => root.render(<ModelHeaderFactCards model={model} dirty={false} />));

	expect(container.textContent).toContain("已建表 · 已核验 V1");
	expect(container.textContent).toContain("已核验加工 V3 · 未生成任务");
	expect(container.textContent).toContain("当前设计 V2 尚未发布");
	expect(container.textContent).not.toContain("与当前设计不同");
});
