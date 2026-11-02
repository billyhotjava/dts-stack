import type {ModelingRelationshipGraph,ModelingRelationshipGraphKind} from "@/api/services/modelingRelationshipGraphService";
export type RelationshipFilters={kind?:ModelingRelationshipGraphKind|"";focus?:string;direction?:"ALL"|"UPSTREAM"|"DOWNSTREAM"};
const UPSTREAM_TARGET=new Set(["DEPENDS_ON","DIMENSION_REFERENCE","DIMENSION_DEFINITION_REFERENCE","STANDARD_BINDING","INDICATOR_DEPENDS_ON"]);
export function filterRelationshipGraph(graph:ModelingRelationshipGraph,filter:RelationshipFilters={}):ModelingRelationshipGraph {
 const {kind,focus,direction="ALL"}=filter;
 if(!kind&&!focus)return graph;
 const seeds=new Set(graph.nodes.filter(n=>(!focus||n.id===focus)&&(!kind||n.kind===kind)).map(n=>n.id));
 const ids=new Set(seeds);
 const depth=focus?Math.min(graph.nodes.length,500):1;
 for(let level=0;level<depth;level++){
  const before=ids.size,frontier=new Set(ids);
  for(const edge of graph.edges){
   if(direction==="ALL"){
    if(frontier.has(edge.source))ids.add(edge.target);
    if(frontier.has(edge.target))ids.add(edge.source);
   }else if(UPSTREAM_TARGET.has(edge.kind)||edge.kind==="INDICATOR_REFERENCE"){
    const consumer=edge.kind==="INDICATOR_REFERENCE"?edge.target:edge.source;
    const source=edge.kind==="INDICATOR_REFERENCE"?edge.source:edge.target;
    if(direction==="UPSTREAM"&&frontier.has(consumer))ids.add(source);
    if(direction==="DOWNSTREAM"&&frontier.has(source))ids.add(consumer);
   }
  }
  if(ids.size===before)break;
 }
 return {...graph,nodes:graph.nodes.filter(n=>ids.has(n.id)),edges:graph.edges.filter(e=>ids.has(e.source)&&ids.has(e.target))};
}
export function mergeRelationshipGraph(previous:ModelingRelationshipGraph,next:ModelingRelationshipGraph):ModelingRelationshipGraph{
 if(previous.planId!==next.planId)return next;
 const nodes=new Map([...previous.nodes,...next.nodes].map(n=>[n.id,n]));
 const edges=new Map([...previous.edges,...next.edges].map(e=>[e.kind+":"+e.source+":"+e.target,e]));
 return {...next,nodes:[...nodes.values()],edges:[...edges.values()]};
}
