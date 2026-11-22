// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelHeaderFactCards } from "./ModelHeaderFactCards";

const api = vi.hoisted(() => ({
	scopes: vi.fn(),
	facts: vi.fn(),
}));
vi.mock("@/api/modelModuleFactsApi", () => ({
	getModelFactScopes: api.scopes,
	getModelModuleFacts: api.facts,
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

it("renders the four fact cards from independent module facts", async () => {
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

	await act(async () => {
		root.render(<ModelHeaderFactCards model={model} dirty={false} />);
	});
	await act(async () => {
		await Promise.resolve();
	});

	expect(container.textContent).toContain("当前设计");
	expect(container.textContent).toContain("已保存");
	expect(container.textContent).toContain("已部署结构");
	expect(container.textContent).toContain("已建表 · 与当前设计一致");
	expect(container.textContent).toContain("加工任务");
	expect(container.textContent).toContain("已启用");
	expect(container.textContent).toContain("最近运行");
});

it("displays explicit read failure instead of fabricating readiness when fact query fails", async () => {
	api.scopes.mockRejectedValue(new Error("network failure"));

	await act(async () => {
		root.render(<ModelHeaderFactCards model={model} dirty />);
	});
	await act(async () => {
		await Promise.resolve();
	});

	expect(container.textContent).toContain("草稿 · 未保存");
	expect(container.textContent).toContain("读取失败");
	expect(container.textContent).not.toContain("已建表");
});

it("shows the verified version when the observed table belongs to an earlier design revision", async () => {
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

	await act(async () => root.render(<ModelHeaderFactCards model={model} dirty={false} />));

	expect(container.textContent).toContain("已建表 · 已核验 r1");
	expect(container.textContent).toContain("已核验加工 r3 · 未生成任务");
	expect(container.textContent).not.toContain("与当前设计不同");
});
