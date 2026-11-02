import type {PlanningProjectionRow} from "./services/planningProjectionService";
import {Button} from "./PrototypePrimitives";
export function PlanningScopeNavigation({view,rows,value,onChange,onEditCategory}:{
 view:string;rows:PlanningProjectionRow[];value:string;onChange:(id:string)=>void;onEditCategory:(row:PlanningProjectionRow)=>void;
}){
 if(view==="business-domains"){
  const categories=rows.filter(row=>row.source&&!(row.source as {parentId?:string}).parentId);
  return <nav aria-label="业务分类导航" className="dmx-planning-category-nav"><strong>业务分类</strong>
   <Button className={!value?"active":""} onClick={()=>onChange("")}>全部数据域</Button>
   {categories.map(row=><div key={row.id}><Button className={value===row.id?"active":""} onClick={()=>onChange(row.id)}>{row.cells[2]}</Button><Button type="link" onClick={()=>onEditCategory(row)}>维护分类</Button></div>)}
   {!categories.length?<p>暂无业务分类，请先建立分类。</p>:null}
   <small>分类组织数据域；业务过程归属数据域。分类本身不能作为模型的数据域。</small>
  </nav>;
 }
 const key=view==="processes"?"domainId":view==="subjects"?"martId":null;
 if(!key)return null;
 const options=new Map<string,string>();
 rows.forEach(row=>{const id=(row.source as Record<string,unknown>|undefined)?.[key];if(typeof id==="string")options.set(id,row.cells[2]||id);});
 return <label className="dmx-planning-scope-filter">{view==="processes"?"数据域":"所属数据集市"}<select aria-label={view==="processes"?"按数据域筛选业务过程":"按数据集市筛选分析主题"} value={value} onChange={e=>onChange(e.target.value)}>
  <option value="">全部</option>{[...options].map(([id,label])=><option key={id} value={id}>{label}</option>)}
  {value&&!options.has(value)?<option value={value}>当前范围暂无记录</option>:null}
 </select></label>;
}
