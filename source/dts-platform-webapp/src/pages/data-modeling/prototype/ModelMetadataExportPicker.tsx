import {selectedModelingDepartment} from "@/api/modelingAccessApi";
import {useEffect,useRef,useState} from "react";
import {getModelSpecRevision,listModelWorkbenchCatalogPage,type ModelWorkbenchCatalogEntry,type ModelWorkbenchCatalogPage} from "@/api/modelSpecApi";
import {exportModelMetadata,saveModelMetadataDownload,type ModelMetadataSelection} from "@/api/modelMetadataApi";
import useContextStore from "@/store/contextStore";
import {Button,RequestState} from "./PrototypePrimitives";
import {normalizeModelingRequestFailure} from "./services/planningProjectionService";
export function ModelMetadataExportPicker({canMaintain}:{canMaintain:boolean}){
 const activeDepartment=useContextStore(s=>s.activeDept),department=selectedModelingDepartment()||activeDepartment;
 const [page,setPage]=useState(0),[query,setQuery]=useState(""),[result,setResult]=useState<ModelWorkbenchCatalogPage|null>(null);
 const [selected,setSelected]=useState<Record<string,ModelMetadataSelection&{name:string}>>({}),[busy,setBusy]=useState(false),[loading,setLoading]=useState(false),[error,setError]=useState("");
 const epoch=useRef(0),departmentRef=useRef(department);departmentRef.current=department;
 useEffect(()=>{setSelected({});setPage(0);},[department]);
 useEffect(()=>{
  const token=++epoch.current;setLoading(true);setError("");
  const timeout=setTimeout(()=>void listModelWorkbenchCatalogPage({page,size:20,query,status:"ALL"}).then(data=>{if(token===epoch.current)setResult(data);}).catch(e=>{if(token===epoch.current)setError(normalizeModelingRequestFailure(e,"模型目录读取失败").message);}).finally(()=>{if(token===epoch.current)setLoading(false);}),200);
  return()=>{clearTimeout(timeout);epoch.current++;};
 },[page,query,department]);
 const choose=async(row:ModelWorkbenchCatalogEntry,checked:boolean)=>{
  const key=row.id+":"+row.revision;
  if(!checked){setSelected(current=>{const next={...current};delete next[key];return next;});return;}
  if(Object.keys(selected).length>=50)return setError("一次最多选择50个模型修订");
  setBusy(true);setError("");const captured=departmentRef.current;
  try{const revision=await getModelSpecRevision(row.id,row.revision);if(captured===departmentRef.current)setSelected(current=>({...current,[key]:{modelSpecId:revision.id,revision:revision.revision,checksum:revision.checksum,name:revision.name}}));}
  catch(e){setError(normalizeModelingRequestFailure(e,"固定修订读取失败").message);}
  finally{setBusy(false);}
 };
 const download=async()=>{
  if(busy||!canMaintain||!Object.keys(selected).length)return;setBusy(true);setError("");
  try{saveModelMetadataDownload(await exportModelMetadata(Object.values(selected).map(({name,...pin})=>pin)),"model-metadata.zip");}
  catch(e){setError(normalizeModelingRequestFailure(e,"模型导出失败，请重试").message);}
  finally{setBusy(false);}
 };
 return <section aria-label="固定修订模型导出" className="dmx-panel"><h2>模型与数据字典导出</h2>
  <p>选择保留跨页；导出固定的模型修订及其引用。文件包括Excel、HTML字典和校验清单，不含业务行、SQL或连接凭据。</p>
  <label>搜索模型<input aria-label="搜索待导出模型" value={query} disabled={busy} onChange={e=>{setQuery(e.target.value);setPage(0);}}/></label>
  {loading?<RequestState kind="loading" title="正在读取模型目录" description="按当前账号与部门分页读取"/>:error?<p role="alert">{error}</p>:null}
  {!loading&&result&&!result.content.some(row=>row.kind==="MODEL_SPEC")?<p>当前页没有可导出的模型，可调整搜索条件或翻页。</p>:null}
  <ul>{result?.content.filter(row=>row.kind==="MODEL_SPEC").map(row=><li key={row.id}><label><input type="checkbox" disabled={!canMaintain||busy||loading} checked={Boolean(selected[row.id+":"+row.revision])} onChange={e=>void choose(row,e.target.checked)}/>{row.name} · r{row.revision}</label></li>)}</ul>
  <Button disabled={page===0||busy||loading} onClick={()=>setPage(p=>p-1)}>上一页模型</Button><span>第 {page+1}/{result?.totalPages||1} 页</span><Button disabled={busy||loading||!result||page+1>=result.totalPages} onClick={()=>setPage(p=>p+1)}>下一页模型</Button>
  <p>已固定选择 {Object.keys(selected).length} 个修订</p><ul>{Object.entries(selected).map(([key,pin])=><li key={key}>{pin.name} · r{pin.revision} <Button disabled={busy} onClick={()=>setSelected(current=>{const next={...current};delete next[key];return next;})}>移除选择</Button></li>)}</ul>
  <Button primary disabled={busy||!canMaintain||!Object.keys(selected).length} onClick={()=>void download()}>{busy?"处理中…":"导出所选修订"}</Button>
 </section>;
}
