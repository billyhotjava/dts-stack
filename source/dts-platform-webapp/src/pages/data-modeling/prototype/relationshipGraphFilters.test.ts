import {expect,it} from "vitest";
import type {ModelingRelationshipGraph} from "@/api/services/modelingRelationshipGraphService";
import {filterRelationshipGraph} from "./relationshipGraphFilters";
const graph:ModelingRelationshipGraph={planId:"p",truncated:false,nodes:[
 {id:"ods",kind:"MODEL",label:"台账"},{id:"fact",kind:"MODEL",label:"明细"},
 {id:"metric",kind:"INDICATOR",label:"指标"},{id:"standard",kind:"STANDARD",label:"标准"}
],edges:[{source:"fact",target:"ods",kind:"DEPENDS_ON"},{source:"ods",target:"metric",kind:"INDICATOR_REFERENCE"},{source:"fact",target:"standard",kind:"STANDARD_BINDING"}]};
it("follows consumer-to-source dependencies upstream and indicators downstream",()=>{
 const up=filterRelationshipGraph(graph,{focus:"fact",direction:"UPSTREAM"});
 expect(up.nodes.map(n=>n.id).sort()).toEqual(["fact","ods","standard"]);
 const down=filterRelationshipGraph(graph,{focus:"ods",direction:"DOWNSTREAM"});
 expect(down.nodes.map(n=>n.id).sort()).toEqual(["fact","metric","ods"]);
});
it("uses actual type identities as focus and retains connected endpoints",()=>{
 const result=filterRelationshipGraph(graph,{kind:"STANDARD"});
 expect(result.nodes.map(n=>n.id).sort()).toEqual(["fact","standard"]);
});
it("does not silently switch from a missing focus to the full graph",()=>{
 expect(filterRelationshipGraph(graph,{focus:"absent",direction:"UPSTREAM"}).nodes).toEqual([]);
 expect(filterRelationshipGraph({...graph,edges:[...graph.edges,{source:"ods",target:"fact",kind:"DEPENDS_ON"}]},{focus:"fact",direction:"UPSTREAM"}).nodes).toHaveLength(3);
});
