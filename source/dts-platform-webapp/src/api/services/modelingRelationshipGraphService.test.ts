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

vi.mock("../modelDeliveryStatusApi", () => ({getModelWorkbenchSummaries:apiMocks.summaries}));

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

    it("hydrates model readiness in bounded batches instead of displaying definition status", async () => {
        apiMocks.getGraph.mockResolvedValue({planId:"plan-1",nodes:[{id:"model:1",kind:"MODEL",label:"模型",status:"PUBLISHED",route:"/modeling/workbench?assetId=model-1&revision=1"}],edges:[],truncated:false});
        const progress={state:"NOT_READY",message:"请配置接入任务",upstreams:[]};
        apiMocks.summaries.mockResolvedValue([{modelSpecId:"model-1",progress}]);
        const graph=await loadModelingRelationshipGraph("plan-1",{view:"models"});
        expect(apiMocks.summaries).toHaveBeenCalledWith(["model-1"]);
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
