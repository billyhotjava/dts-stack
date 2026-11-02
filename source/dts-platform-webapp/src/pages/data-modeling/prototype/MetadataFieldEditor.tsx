import {useState} from "react";
import type {ModelSpecField} from "@/features/modeling/contracts/modelSpecV2Contract";
import {Button} from "./PrototypePrimitives";
export function MetadataFieldEditor({fields,onChange,disabled=false}:{fields:ModelSpecField[];onChange:(fields:ModelSpecField[])=>void;disabled?:boolean}){
 const [page,setPage]=useState(0),current=Math.min(page,Math.max(0,Math.ceil(fields.length/30)-1));
 const update=(index:number,patch:Partial<ModelSpecField>)=>onChange(fields.map((field,i)=>i===index?{...field,...patch}:field));
 return <><div className="dmx-table-scroll"><table className="dmx-table"><thead><tr><th>字段英文名</th><th>显示名</th><th>数据类型</th><th>字段作用</th><th>可空</th><th>密级</th></tr></thead><tbody>
  {fields.slice(current*30,current*30+30).map((f,index)=>{const i=index+current*30;return <tr key={i}>
   <td><input aria-label={"元数据字段"+(i+1)+"英文名"} disabled={disabled} value={f.name} onChange={e=>update(i,{name:e.target.value})}/></td>
   <td><input aria-label={"元数据字段"+(i+1)+"显示名"} disabled={disabled} value={f.displayName||""} onChange={e=>update(i,{displayName:e.target.value})}/></td>
   <td><input aria-label={"元数据字段"+(i+1)+"类型"} disabled={disabled} value={f.dataType} onChange={e=>update(i,{dataType:e.target.value})}/></td>
   <td><select disabled={disabled} value={f.role} onChange={e=>update(i,{role:e.target.value as ModelSpecField["role"]})}>{(["ATTRIBUTE","KEY","TIME","MEASURE"] as const).map(t=><option key={t} value={t}>{({ATTRIBUTE:"属性",KEY:"业务键",TIME:"时间",MEASURE:"度量"})[t]}</option>)}</select></td>
   <td><input type="checkbox" disabled={disabled} checked={f.nullable===true} onChange={e=>update(i,{nullable:e.target.checked})}/></td>
   <td><select disabled={disabled} value={f.securityLevel||""} onChange={e=>update(i,{securityLevel:e.target.value})}><option value="">请确认密级</option>{[["PUBLIC","公开"],["INTERNAL","内部"],["SECRET","秘密"],["CONFIDENTIAL","机密"]].map(([v,n])=><option key={v} value={v}>{n}</option>)}</select></td>
  </tr>})}
 </tbody></table></div>
 {fields.length>30?<nav aria-label="元数据字段分页"><Button disabled={current===0} onClick={()=>setPage(current-1)}>上一页字段</Button><span>{current+1}/{Math.ceil(fields.length/30)}</span><Button disabled={(current+1)*30>=fields.length} onClick={()=>setPage(current+1)}>下一页字段</Button></nav>:null}</>;
}
