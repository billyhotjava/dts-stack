import {useState,type ReactNode} from "react";
import {NavLink} from "react-router";
import {Button} from "./PrototypePrimitives";
import type {IndicatorDefinition,MetricType} from "./services/indicatorProjectionService";
const TYPES:[string,MetricType][]=[["atomic","原子指标"],["derived","派生指标"],["composite","复合指标"],["modifiers","修饰词"],["periods","时间周期"]];
export function MetricWorkspaceLayout({view,rows,selectedId,query,onQuery,onChoose,busy,children}:{
 view:string;rows:IndicatorDefinition[];selectedId:string;query:string;onQuery:(value:string)=>void;
 onChoose:(row:IndicatorDefinition)=>void;busy:boolean;children:ReactNode;
}){
 const [page,setPage]=useState(0),current=Math.min(page,Math.max(0,Math.ceil(rows.length/30)-1));
 return <div className="dmx-metric-three-column">
  <nav aria-label="指标类型" className="dmx-metric-type-nav">{TYPES.map(([key,name])=><NavLink key={key} to={"/data-modeling/metrics/"+key} className={view===key?"active":""}>{name}</NavLink>)}</nav>
  <aside aria-label="指标目录" className="dmx-metric-directory">
   <label>搜索指标目录<input aria-label="搜索指标目录" value={query} onChange={e=>{onQuery(e.target.value);setPage(0);}}/></label>
   <p>当前目录 {rows.length} 项</p>
   {rows.slice(current*30,current*30+30).map(row=><Button key={row.id||row.code} disabled={busy} className={row.id===selectedId?"active":""} onClick={()=>onChoose(row)}><strong>{row.name}</strong><small>{row.code} · {row.version||"草稿"}</small></Button>)}
   {!rows.length?<p>当前类型和筛选条件下暂无指标。</p>:null}
   {rows.length>30?<nav aria-label="指标目录分页"><Button disabled={current===0||busy} onClick={()=>setPage(current-1)}>上一页目录</Button><Button disabled={(current+1)*30>=rows.length||busy} onClick={()=>setPage(current+1)}>下一页目录</Button></nav>:null}
  </aside>
  <div className="dmx-metric-detail-area">{children}</div>
 </div>;
}
