import {expect,it} from "vitest";
import {scopePlanningRows} from "./planningScope";
const category={id:"cat",cells:["业务分类","CAT","分类"],source:{id:"cat",parentId:null}};
const domain={id:"domain",cells:["数据域","DOM","业务域","分类"],source:{id:"domain",parentId:"cat"}};
const other={id:"other",cells:["数据域","OTH","其他域"],source:{id:"other",parentId:"other-cat"}};
it("keeps category navigation out of the domain table without changing identities",()=>{
 expect(scopePlanningRows("business-domains",[category,domain,other],"cat")).toEqual([{...domain,cells:domain.cells.slice(1)}]);
 expect(scopePlanningRows("business-domains",[category,domain,other],"missing")).toEqual([]);
});
it("filters processes by stable domain identity and subjects by mart identity",()=>{
 const row={id:"id:register",cells:["register","登记"],source:{domainId:"domain",martId:"mart"}};
 expect(scopePlanningRows("processes",[row],"domain")).toEqual([row]);
 expect(scopePlanningRows("processes",[row],"name")).toEqual([]);
 expect(scopePlanningRows("subjects",[row],"mart")).toEqual([row]);
 expect(scopePlanningRows("subjects",[row],"other-mart")).toEqual([]);
});
it("preserves legacy views and treats no scope as all rows within the current view",()=>{
 expect(scopePlanningRows("business-domains",[category,domain],"")).toHaveLength(1);
 expect(scopePlanningRows("domains",[domain],"")).toEqual([domain]);
});
