import {selectedModelingDepartment} from "@/api/modelingAccessApi";
import {useEffect,useRef,useState} from "react";
import {Link} from "react-router";
import useContextStore from "@/store/contextStore";
import {useUserInfo} from "@/store/userStore";
import {findModelMetadataOperation,inspectModelMetadataFile,type ModelMetadataPreview,type ModelMetadataRow} from "@/api/modelMetadataApi";
import type {ModelSpecField,ModelSpecView} from "@/features/modeling/contracts/modelSpecV2Contract";
import {MetadataFieldEditor} from "./MetadataFieldEditor";
import {Button,Modal} from "./PrototypePrimitives";
import {loadMetadataDefinitionContext} from "./services/modelMetadataContext";
import {applyMetadataDefinition,metadataDraft} from "./services/modelMetadataDraft";
import type {ModelSpecDraft,ModelWorkbenchContext} from "./services/modelWorkbenchService";
import {normalizeModelingRequestFailure} from "./services/planningProjectionService";
type Entry={source:ModelMetadataRow;draft:ModelSpecDraft;selected:boolean;error:string;saved?:ModelSpecView;unknown?:boolean};
const UUID=/^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i;
export function ModelMetadataImportDialog({mode,onClose,onFields}:{mode:"MODELS"|"FIELDS";onClose:()=>void;onFields?:(fields:ModelSpecField[])=>void}){
 const activeDepartment=useContextStore(s=>s.activeDept),department=selectedModelingDepartment()||activeDepartment,user=useUserInfo(),ownerId=String(user?.id||"");
 const scopeKey="dts.model-metadata.operations."+ownerId+"."+String(department||"");
 const [file,setFile]=useState<File|null>(null),[level,setLevel]=useState(""),[sheet,setSheet]=useState(0),[header,setHeader]=useState(1);
 const [sheetNames,setSheetNames]=useState<string[]>([]);
 const [preview,setPreview]=useState<ModelMetadataPreview|null>(null),[fields,setFields]=useState<ModelSpecField[]>([]),[entries,setEntries]=useState<Entry[]>([]),[active,setActive]=useState(0);
 const [context,setContext]=useState<ModelWorkbenchContext|null>(null),[warnings,setWarnings]=useState<string[]>([]);
 const [busy,setBusy]=useState(false),[failure,setFailure]=useState(""),[ack,setAck]=useState(false),[pending,setPending]=useState<string[]>([]);
 const epoch=useRef(0),scopeRef=useRef(scopeKey);scopeRef.current=scopeKey;
 const remember=(id:string,keep:boolean)=>{
  let ids:string[]=[];
  try{const raw=JSON.parse(sessionStorage.getItem(scopeRef.current)||"[]");if(Array.isArray(raw))ids=raw.filter(v=>typeof v==="string"&&UUID.test(v)).slice(0,50);}catch{}
  ids=keep?[...new Set([...ids,id])]:ids.filter(v=>v!==id);
  sessionStorage.setItem(scopeRef.current,JSON.stringify(ids));setPending(ids);
 };
 useEffect(()=>{
  epoch.current++;setFile(null);setPreview(null);setSheetNames([]);setEntries([]);setFields([]);setContext(null);setFailure("");setAck(false);setBusy(false);
  try{const raw=JSON.parse(sessionStorage.getItem(scopeKey)||"[]");setPending(Array.isArray(raw)?raw.filter(v=>typeof v==="string"&&UUID.test(v)).slice(0,50):[]);}catch{setPending([]);}
  return()=>{epoch.current++;};
 },[scopeKey]);
 const resetPreview=()=>{epoch.current++;setPreview(null);setEntries([]);setFields([]);setAck(false);setFailure("");};
 const inspect=async()=>{
  if(!file||!level||busy)return;
  if(file.size>5*1024*1024||!file.name.toLowerCase().endsWith(".xlsx"))return setFailure("请选择不超过5MB的xlsx文件");
  const sequence=++epoch.current,captured=scopeRef.current;setBusy(true);setFailure("");setAck(false);
  try{
   const result=await inspectModelMetadataFile(file,mode,level,sheet,header);
   const catalogs=mode==="MODELS"?await loadMetadataDefinitionContext():null;
   if(sequence!==epoch.current||captured!==scopeRef.current)return;
   setPreview(result);setSheetNames(result.sheetNames);setFields(result.recognizedFields);setWarnings(catalogs?.warnings||[]);
   if(catalogs){setContext(catalogs.context);setEntries(result.models.map(source=>({source,draft:{...metadataDraft(source,catalogs.context),creationOperationId:result.operationIds[source.modelKey]},selected:true,error:""})));setActive(0);}
  }catch(e){if(sequence===epoch.current)setFailure(normalizeModelingRequestFailure(e,"文件检查失败，请重试。").message);}
  finally{if(sequence===epoch.current)setBusy(false);}
 };
 const recover=async(id:string)=>{
  if(busy)return;const captured=scopeRef.current;setBusy(true);setFailure("");
  try{
   const model=await findModelMetadataOperation(id);
   if(captured!==scopeRef.current)return;
   if(!model){setFailure("尚未查到可访问的模型结果；申请可能仍在执行，请稍后再查询，勿更换申请标识重复创建。");return;}
   remember(id,false);
   setEntries(current=>current.map(e=>e.draft.creationOperationId===id?{...e,saved:model,unknown:false,error:""}:e));
   setFailure("已找回模型："+model.name+"，当前修订 r"+model.revision+"。请在模型工作区继续。");
  }catch(e){if(captured===scopeRef.current)setFailure(normalizeModelingRequestFailure(e,"申请结果查询失败").message);}
  finally{if(captured===scopeRef.current)setBusy(false);}
 };
 const apply=async()=>{
  if(busy||!ack)return;
  if(mode==="FIELDS"){
   const names=fields.map(f=>f.name.trim());
   if(!fields.length||fields.length>500||new Set(names).size!==names.length||names.some(v=>!/^[a-z_][a-z0-9_]{0,62}$/.test(v))||fields.some(f=>!f.dataType||!f.securityLevel))return setFailure("请确认唯一的字段英文名、数据类型与密级");
   try{onFields?.(fields);onClose();}catch(e){setFailure(normalizeModelingRequestFailure(e,"字段加入失败").message);}return;
  }
  if(!context)return;
  const sequence=epoch.current,captured=scopeRef.current;setBusy(true);setFailure("");
  try{
   for(const entry of entries.filter(e=>e.selected&&!e.saved)){
    if(sequence!==epoch.current||captured!==scopeRef.current)break;
    const key=entry.draft.creationOperationId;
    if(!UUID.test(key)){setFailure("申请标识缺失，请重新检查文件");break;}
    remember(key,true);
    try{
     const result=await applyMetadataDefinition(entry.source,entry.draft,context,ownerId);
     if(sequence!==epoch.current||captured!==scopeRef.current)break;
     remember(key,false);setEntries(current=>current.map(e=>e.draft.creationOperationId===key?{...e,saved:result.model,error:"",unknown:false}:e));
    }catch(e){
     if(sequence!==epoch.current||captured!==scopeRef.current)break;
     const status=Number((e as any)?.response?.status||0),unknown=!(e as any)?.metadataRequestNotSent&&(status===0||[502,503,504].includes(status));
     if(!unknown)remember(key,false);
     setEntries(current=>current.map(row=>row.draft.creationOperationId===key?{...row,error:normalizeModelingRequestFailure(e,"草稿保存失败").message,unknown}:row));
    }
   }
  }catch(e){if(sequence===epoch.current)setFailure(normalizeModelingRequestFailure(e,"草稿保存未完成").message);}finally{if(sequence===epoch.current)setBusy(false);}
 };
 const patch=(patch:Partial<ModelSpecDraft>)=>setEntries(current=>current.map((entry,index)=>index===active?{...entry,draft:{...entry.draft,...patch},error:""}:entry));
 const selected=entries[active],locked=busy||Boolean(selected?.saved)||Boolean(selected?.unknown);
 const close=()=>{if(busy)return;if(entries.some(e=>!e.saved)&&!window.confirm("仍有未保存的模型定义，确认关闭？待确认申请标识会保留。"))return;onClose();};
 return <Modal wide title={mode==="MODELS"?"导入Excel模型定义":"从Excel识别字段"} onClose={close} footer={<><Button disabled={busy} onClick={close}>关闭</Button><Button primary disabled={busy||!preview||!ack||mode==="MODELS"&&!entries.some(e=>e.selected&&!e.saved)} onClick={()=>void apply()}>{busy?"处理中…":mode==="FIELDS"?"加入当前草稿":"保存所选模型草稿"}</Button></>}>
  <div className="mb-3 flex items-center justify-center gap-2 rounded-md border border-dashed border-red-200 bg-red-50 px-4 py-2 text-center text-sm font-medium text-red-700"><span className="text-red-500">★</span><span className="text-center">非密模块禁止处理涉密数据</span></div>
  <div className="dmx-form-grid"><label>选择文件<input type="file" accept=".xlsx" disabled={busy} onChange={e=>{resetPreview();setSheetNames([]);setSheet(0);setHeader(1);setFile(e.target.files?.[0]||null);}}/></label>
   <label>文件密级<select value={level} disabled={busy} onChange={e=>{resetPreview();setLevel(e.target.value);}}><option value="">请明确选择密级</option>{[["PUBLIC","公开"],["INTERNAL","内部"],["SECRET","秘密"],["CONFIDENTIAL","机密"]].map(([v,n])=><option key={v} value={v}>{n}</option>)}</select></label>
   {mode==="FIELDS"?<><label>工作表<select disabled={busy} value={sheet} onChange={e=>{resetPreview();setSheet(Number(e.target.value));}}>{sheetNames.length?sheetNames.map((n,i)=><option key={n} value={i}>{n}</option>) : <option value={0}>第1个工作表</option>}</select></label><label>表头行（从1开始）<input disabled={busy} type="number" min={1} max={50} value={header} onChange={e=>{resetPreview();setHeader(Number(e.target.value));}}/></label></>:null}
  </div><Button disabled={busy||!file||!level} onClick={()=>void inspect()}>检查文件并生成预览</Button>
  {failure?<p role="alert">{failure}</p>:null}{warnings.map(w=><p role="alert" key={w}>{w}</p>)}
  {pending.length?<details><summary>待确认申请（{pending.length}）</summary>{pending.map(id=><p key={id}>{id} <Button disabled={busy} onClick={()=>void recover(id)}>查询原申请结果</Button></p>)}</details>:null}
  {preview?<><p>文件校验码：{preview.sourceChecksum}</p>{preview.notes.map(n=><p key={n}>{n}</p>)}
   {mode==="FIELDS"?<MetadataFieldEditor fields={fields} onChange={setFields} disabled={busy}/>:<>
    <nav aria-label="待导入模型">{entries.map((entry,index)=><div key={entry.source.modelKey}><input type="checkbox" checked={entry.selected} disabled={busy||Boolean(entry.saved)} onChange={e=>setEntries(rows=>rows.map((r,i)=>i===index?{...r,selected:e.target.checked}:r))}/><Button disabled={busy} onClick={()=>setActive(index)}>{entry.draft.name} · {entry.saved?"草稿已保存":entry.unknown?"结果待确认":"待保存"}</Button>{entry.saved?<Link to={"/data-modeling/dimensions/workbench?modelSpecId="+encodeURIComponent(entry.saved.id)}>打开模型</Link>:null}{entry.error?<p role="alert">{entry.error}</p>:null}</div>)}</nav>
    {selected&&context?<><fieldset disabled={locked} className="dmx-editor-fieldset"><div className="dmx-form-grid">
     <label>模型名称<input value={selected.draft.name} onChange={e=>patch({name:e.target.value})}/></label><label>物理表英文名<input value={selected.draft.physicalName} onChange={e=>patch({physicalName:e.target.value})}/></label>
     <label>数据域<select value={selected.draft.domainId} onChange={e=>patch({domainId:e.target.value})}><option value="">草稿阶段暂不绑定</option>{context.domains.filter(d=>d.parentCode).map(d=><option key={d.id} value={d.id}>{d.name}</option>)}</select></label>
     <label>粒度说明<input value={selected.draft.grainStatement} onChange={e=>patch({grainStatement:e.target.value})}/></label>
     {selected.draft.createKind==="dimension-table"?<label>维度定义<select value={selected.draft.dimensionDefinitionId} onChange={e=>{const definition=context.dimensions.find(d=>d.id===e.target.value);setEntries(rows=>rows.map((r,i)=>i===active?{...r,source:{...r.source,dimensionDefinitionId:e.target.value,dimensionRevision:definition?.revision||null},draft:{...r.draft,dimensionDefinitionId:e.target.value}}:r));}}><option value="">请选择当前有效定义</option>{context.dimensions.filter(d=>d.status==="CURRENT").map(d=><option key={d.id} value={d.id}>{d.name} · r{d.revision}</option>)}</select></label>:null}
     {selected.draft.createKind==="fact"?<><label>业务过程固定标识<input value={selected.draft.businessProcessId||""} onChange={e=>patch({businessProcessId:e.target.value})}/></label><label>事实类型<input value={selected.draft.factShape} onChange={e=>patch({factShape:e.target.value as ModelSpecDraft["factShape"]})}/></label><label>时间语义类型<input value={selected.draft.timeSemanticsType} onChange={e=>patch({timeSemanticsType:e.target.value as ModelSpecDraft["timeSemanticsType"]})}/></label><label>时间字段（逗号分隔）<input value={selected.draft.timeSemanticsFields.join(",")} onChange={e=>patch({timeSemanticsFields:e.target.value.split(",").map(v=>v.trim()).filter(Boolean)})}/></label></>:null}
     {selected.draft.createKind==="application"?<><label>数据集市<select value={selected.draft.dataMartId||""} onChange={e=>patch({dataMartId:e.target.value,subjectDomainId:""})}><option value="">草稿阶段暂不绑定</option>{context.dataMarts.map(m=><option key={m.id} value={m.id}>{m.name}</option>)}</select></label><label>分析主题<select value={selected.draft.subjectDomainId||""} onChange={e=>patch({subjectDomainId:e.target.value})}><option value="">草稿阶段暂不绑定</option>{context.subjectDomains.filter(m=>m.martId===selected.draft.dataMartId).map(m=><option key={m.id} value={m.id}>{m.name}</option>)}</select></label><label>消费场景<input value={selected.draft.consumptionScenario} onChange={e=>patch({consumptionScenario:e.target.value})}/></label></>:null}
    </div></fieldset><MetadataFieldEditor fields={selected.draft.fields} disabled={locked} onChange={next=>{const names=new Map(selected.draft.fields.map((f,i)=>[f.name,next[i]?.name||f.name]));patch({fields:next,standardBindings:selected.draft.standardBindings.map(b=>({...b,fieldName:names.get(b.fieldName)||b.fieldName}))});}}/></>:null}
   </>}
   <label><input type="checkbox" checked={ack} disabled={busy} onChange={e=>setAck(e.target.checked)}/>我已确认所选结构、字段类型、密级和固定引用；本次仅形成草稿</label>
  </>:null}
 </Modal>;
}
