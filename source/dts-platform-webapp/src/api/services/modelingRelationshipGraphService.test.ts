import { beforeEach, describe, expect, it, vi } from "vitest";
import {
	classifyModelingRelationshipGraphFailure,
	loadModelingRelationshipGraph,
	modelingRelationshipNodePath,
} from "./modelingRelationshipGraphService";

const apiMocks = vi.hoisted(() => ({
	getGraph: vi.fn(),
	listPlans: vi.fn(),
    summaries: vi.fn(),
}));

vi.mock("../warehousePlanApi", () => ({
	getWarehousePlanRelationshipGraph: apiMocks.getGraph,
	listWarehousePlans: apiMocks.listPlans,
}));

vi.mock("@/api/apiClient", () => ({ default: {} }));

vi.mock("../modelDeliveryStatusApi", async (original) => ({
	...await original<typeof import("../modelDeliveryStatusApi")>(),
	getModelWorkbenchSummaries: apiMocks.summaries,
}));

beforeEach(() => {
	apiMocks.getGraph.mockReset();
	apiMocks.listPlans.mockReset();
    apiMocks.summaries.mockReset().mockResolvedValue([]);
});

describe("modelingRelationshipGraphService", () => {
	it("loads an unfiltered bounded graph so both ends of standard and indicator edges survive", async () => {
		apiMocks.getGraph.mockResolvedValue({ planId: "plan-1", nodes: [], edges: [], truncated: false });

		await loadModelingRelationshipGraph("plan-1", { view: "standards", query: "  客户  ", cursor: "cursor-1" });

		expect(apiMocks.getGraph).toHaveBeenCalledWith("plan-1", { limit: 500, cursor: "cursor-1" });
	});

	it("hydrates four-state progress in summary windows of at most 50 models", async () => {
		const ids = Array.from({ length: 101 }, (_, index) => "model-" + index);
		apiMocks.getGraph.mockResolvedValue({
			planId: "plan-1",
			nodes: ids.map((id) => ({
				id: "model:" + id,
				kind: "MODEL",
				status: "PUBLISHED",
				route: "/modeling/workbench?assetId=" + id + "&revision=1",
			})),
			edges: [],
			truncated: false,
		});
		const progress = { state: "NOT_READY", message: "请配置接入任务", upstreams: [] };
		apiMocks.summaries.mockResolvedValueOnce([{ modelSpecId: ids[0], progress }]);
		const graph = await loadModelingRelationshipGraph("plan-1", { view: "models" });
		expect(apiMocks.summaries.mock.calls).toEqual([[ids.slice(0, 50)], [ids.slice(50, 100)], [ids.slice(100)]]);
		expect(graph.nodes[0].progress).toEqual(progress);
	});

	it("translates the canonical backend legacy detail route into the new modeling workspace", () => {
		expect(
			modelingRelationshipNodePath({
				kind: "MODEL",
				route: "/modeling/workbench?planId=plan-1&module=models&assetId=model-1&revision=3",
			}),
		).toBe("/data-modeling/dimensions/workbench?modelSpecId=model-1&revision=3");
		expect(modelingRelationshipNodePath({ kind: "MODEL", route: "https://example.com/unsafe" })).toBeNull();
		expect(
			modelingRelationshipNodePath({
				kind: "STANDARD",
				route: "/modeling/workbench?assetId=standard-1&version=2",
			}),
		).toBeNull();
	});

	it("classifies authorization failures without falling back to local data", () => {
		expect(classifyModelingRelationshipGraphFailure({ response: { status: 403 } })).toEqual({
			kind: "permission",
			message: "当前账号无权访问模型关系图，请联系管理员授权。",
		});
	});
});
