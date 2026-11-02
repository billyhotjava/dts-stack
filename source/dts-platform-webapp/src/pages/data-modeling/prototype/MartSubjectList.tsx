import {useCallback,useEffect,useRef,useState} from "react";
import {listSubjectDomains} from "@/api/subjectDomainApi";
import type {SubjectDomainView} from "@/features/modeling/contracts/subjectDomainContract";
import {SubjectDomainForm} from "./PlanningEditors";
import {Button,RequestState,Status} from "./PrototypePrimitives";
import {normalizeModelingRequestFailure} from "./services/planningProjectionService";
export function MartSubjectList({martId,canMaintain}:{martId:string;canMaintain:boolean}){
 const [rows,setRows]=useState<SubjectDomainView[]>([]),[offset,setOffset]=useState(0),[loading,setLoading]=useState(false),[error,setError]=useState("");
 const [editing,setEditing]=useState<SubjectDomainView|"new"|null>(null),[dirty,setDirty]=useState(false);
 const epoch=useRef(0);
 const load=useCallback(async()=>{
  const sequence=++epoch.current;setLoading(true);setError("");
  try{const result=await listSubjectDomains({martId,offset,limit:31});if(!Array.isArray(result))throw new Error("分析主题目录返回无效，请重试");if(sequence===epoch.current)setRows(result);}
  catch(e){if(sequence===epoch.current)setError(normalizeModelingRequestFailure(e,"分析主题读取失败").message);}
  finally{if(sequence===epoch.current)setLoading(false);}
 },[martId,offset]);
 useEffect(()=>{void load();return()=>{epoch.current++;};},[load]);
 const choose=(row:SubjectDomainView|"new"|null)=>{if(dirty&&!window.confirm("分析主题修改尚未保存，确认放弃？"))return;setDirty(false);setEditing(row);};
 return <section aria-label="集市分析主题"><h3>分析主题（原主题域）</h3><p>分析主题描述本集市的分析用途，业务归属继续引用数据域。</p>
  {editing?<div onChange={()=>setDirty(true)}><Button onClick={()=>choose(null)}>返回主题列表</Button>
   <SubjectDomainForm key={editing==="new"?"new":editing.id} initial={editing==="new"?null:editing} initialMartId={martId} canMaintain={canMaintain} onDone={async()=>{setDirty(false);setEditing(null);await load();}}/>
  </div>:<>
   <Button disabled={!canMaintain||loading} onClick={()=>choose("new")}>新建分析主题</Button><Button disabled={loading} onClick={()=>void load()}>刷新分析主题</Button>
   {loading?<RequestState kind="loading" title="正在读取分析主题" description="只读取当前集市中的主题"/>:error?<RequestState kind="error" title="分析主题读取失败" description={error} onRetry={()=>void load()}/>:rows.length?<ul>{rows.slice(0,30).map(row=><li key={row.id}><Button type="link" onClick={()=>choose(row)}>{row.name} · {row.code}</Button> <Status>{({DRAFT:"草稿",CURRENT:"已确认",RETIRED:"已退役"})[row.status]}</Status></li>)}</ul>:<p>当前集市暂无分析主题。</p>}
   <nav aria-label="分析主题分页"><Button disabled={offset===0||loading} onClick={()=>setOffset(Math.max(0,offset-30))}>上一页主题</Button><span>第 {Math.floor(offset/30)+1} 页</span><Button disabled={rows.length<=30||loading} onClick={()=>setOffset(offset+30)}>下一页主题</Button></nav>
  </>}
 </section>;
}
