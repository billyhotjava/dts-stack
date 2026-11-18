// @vitest-environment jsdom
import {describe,it,expect,vi} from "vitest";
const mocks=vi.hoisted(()=>({models:vi.fn(),summaries:vi.fn()}));
vi.mock("@/api/modelSpecApi",()=>({listModelSpecs:mocks.models}));
vi.mock("@/api/modelDeliveryStatusApi",()=>({getModelWorkbenchSummaries:mocks.summaries}));
vi.mock("./planningCatalogDomainService",()=>({listPlanningCatalogDomains:async()=>[]}));
vi.mock("@/api/services/modelingOverviewFactService",()=>({listStandardsForModelingOverview:async()=>[],listIndicatorsForModelingOverview:async()=>[]}));
import {loadModelingOverviewProjection} from "./planningProjectionService";
describe("overview current progress",()=>{
    it("uses the same backend progress as the list, regardless of definition publication",async()=>{
        mocks.models.mockResolvedValue([
            {id:"model-1",name:"已发布定义",modelType:"SOURCE",status:"PUBLISHED",revision:2,updatedAt:"2026-11-18T01:00:00Z"},
            {id:"model-2",name:"已修改定义",modelType:"FACT",status:"DRAFT",revision:3,updatedAt:"2026-11-17T01:00:00Z"},
        ]);
        mocks.summaries.mockResolvedValue([{modelSpecId:"model-1",progress:{state:"NOT_READY"}},{modelSpecId:"model-2",progress:{state:"NEEDS_ATTENTION"}}]);
        const result=await loadModelingOverviewProjection();
        expect(mocks.summaries).toHaveBeenCalledWith(["model-1","model-2"]);
        expect(result.recentModels.map(row=>row.progress?.state)).toEqual(["NOT_READY","NEEDS_ATTENTION"]);
    });
});
