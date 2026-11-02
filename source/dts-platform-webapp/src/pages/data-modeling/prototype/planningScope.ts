import type {PlanningProjectionRow} from "./services/planningProjectionService";
export function scopePlanningRows(view:string,rows:PlanningProjectionRow[],scopeId:string):PlanningProjectionRow[] {
 return rows.filter(row=>{
  const source=row.source as Record<string,unknown>|undefined;
  if(view==="business-domains")return Boolean(source?.parentId)&&(!scopeId||source?.parentId===scopeId);
  if(!scopeId)return true;
  if(view==="processes")return source?.domainId===scopeId;
  if(view==="subjects")return source?.martId===scopeId;
  return true;
 }).map(row=>view==="business-domains"?{...row,cells:row.cells.slice(1)}:row);
}
