// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelMaterializationStatusCard, resolveMaterializationPresentation } from "./ModelMaterializationStatus";

const apiMocks = vi.hoisted(() => ({ getStatuses: vi.fn(), getSummaries: vi.fn() }));

vi.mock("@/api/modelSpecApi", async (importOriginal) => ({
	...(await importOriginal<typeof import("@/api/modelSpecApi")>()),
	getModelMaterializationStatuses: apiMocks.getStatuses,
}));

vi.mock("@/api/modelDeliveryStatusApi", () => ({ getModelWorkbenchSummaries: apiMocks.getSummaries }));

const model = {
	id: "model-1",
	planId: "plan-1",
	name: "时间维度表",
	revision: 2,
	compatibilityMode: "CANONICAL",
} as ModelSpecView;

const status = {
	modelSpecId: model.id,
	candidateId: "candidate-1",
	candidateVersion: 6,
	environment: "dev",
	candidateStatus: "BUILT",
	candidateUpdatedAt: "2026-08-09T02:47:00Z",
	currentImplementationRevision: 3,
	evidence: {
		candidateEntryId: "entry-1",
		modelSpecId: model.id,
		modelName: model.name,
		modelRevision: 2,
		implementationRevision: 3,
		targetRelation: "public.it_demo_dwd_dim_date",
		runStatus: "BUILT",
		relationState: "VERIFIED",
		attempt: 2,
		finishedAt: "2026-08-09T02:47:00Z",
		observedAt: "2026-08-09T02:47:01Z",
	},
} as const;

let container: HTMLDivElement;
let root: Root;

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	apiMocks.getStatuses.mockReset();
	apiMocks.getSummaries.mockReset();
	apiMocks.getSummaries.mockResolvedValue([
		{
			modelSpecId: model.id,
			readState: "OK",
			progress: {
				state: "READY",
				reasonCode: "MODEL_BUILD_READY",
				message: "构建完成",
				taskId: null,
				executionId: null,
				upstreams: [],
				observedAt: null,
			},
		},
	]);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
});

describe("model materialization status", () => {
	it("renders persisted relation evidence and exposes rematerialization", async () => {
		apiMocks.getStatuses.mockResolvedValue([status]);
		const onOpen = vi.fn();

		await act(async () =>
			root.render(
				<ModelMaterializationStatusCard canMaintain currentImplementationRevision={3} model={model} onOpen={onOpen} />,
			),
		);
		await act(async () => Promise.resolve());

		expect(container.textContent).toContain("已就绪");
		expect(container.textContent).toContain("已构建");
		expect(container.textContent).toContain("public.it_demo_dwd_dim_date");
		expect(container.textContent).toContain("发布单 v6");
		const rebuild = Array.from(container.querySelectorAll("button")).find((item) => item.textContent === "重新构建");
		await act(async () => rebuild?.click());
		expect(onOpen).toHaveBeenCalledOnce();
	});

	it("marks evidence stale when the current implementation pin changed", () => {
		expect(resolveMaterializationPresentation(status, model.revision, 4).key).toBe("STALE");
		expect(
			resolveMaterializationPresentation({ ...status, currentImplementationRevision: 4 }, model.revision).key,
		).toBe("STALE");
		expect(resolveMaterializationPresentation(null, model.revision, 4).key).toBe("NOT_MATERIALIZED");
	});
});

it("shows the same ingestion failure as the list without hiding build evidence", async () => {
	apiMocks.getStatuses.mockResolvedValue([status]);
	apiMocks.getSummaries.mockResolvedValue([
		{
			modelSpecId: model.id,
			readState: "OK",
			progress: {
				state: "NEEDS_ATTENTION",
				reasonCode: "ODS_ROWS_REJECTED",
				message: "字段超长，拒绝 1 行",
				taskId: 44,
				executionId: 75,
				upstreams: [],
				observedAt: null,
			},
		},
	]);
	await act(async () => root.render(<ModelMaterializationStatusCard canMaintain model={model} />));
	expect(container.textContent).toContain("需处理");
	expect(container.textContent).toContain("字段超长，拒绝 1 行");
	expect(container.textContent).toContain("public.it_demo_dwd_dim_date");
	expect(container.querySelector("a")?.getAttribute("href")).toBe("#/foundation/data-sources/access/44");
});
it("shows a summary read failure explicitly", async () => {
	apiMocks.getStatuses.mockResolvedValue([status]);
	apiMocks.getSummaries.mockRejectedValue(new Error("unavailable"));
	await act(async () => root.render(<ModelMaterializationStatusCard canMaintain model={model} />));
	expect(container.textContent).toContain("状态读取失败");
	expect(container.textContent).not.toContain("已就绪");
});
