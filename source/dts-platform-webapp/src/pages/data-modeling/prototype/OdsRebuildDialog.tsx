import {selectedModelingDepartment} from "@/api/modelingAccessApi";
import {useEffect,useRef,useState} from "react";
import {Link} from "react-router";
import useContextStore from "@/store/contextStore";
import {actOdsRebuild,inspectOdsRebuild,listOdsRebuilds,startOdsRebuild,type OdsRebuildJob,type OdsRebuildPreview} from "@/api/odsRebuildApi";
import type {OdsPreparation} from "@/api/odsPreparationApi";
import {Button,Modal} from "./PrototypePrimitives";
import {normalizeModelingRequestFailure} from "./services/planningProjectionService";
const PHASE={PLANNED:"已登记停写保护，等待重建",REBUILT:"结构已重建，等待回填",REFILLED:"回填校验通过，等待业务确认"};
const STATE={ACTIVE:"进行中",COMPLETED:"已完成",CANCELLED:"已取消",RESTORED:"已恢复原表"};
const REASON:Record<string,string>={
 ODS_REBUILD_DISABLED:"当前环境尚未开放重建；需完成恢复能力验证后由管理员通过正式配置启用",
 ODS_EMPTY_DATA_EVIDENCE_REQUIRED:"空表尚无有效零行接入证据，不能通过重建确认数据就绪",
 ODS_REBUILD_ACTIVE:"已有进行中的作业，请继续原作业",
 ODS_REBUILD_MANAGED_EXISTING_TABLE_REQUIRED:"先确认现有表的管理归属",
 ODS_WRITER_NOT_PAUSED:"原接入任务尚未暂停或仍有执行记录",
 ODS_SCHEDULE_NOT_QUIESCENT:"调度未暂停、仍有排队或运行实例，或无法核实状态",
 ODS_UNBOUND_WRITERS_REQUIRE_REVIEW:"存在未绑定模型的活动任务，需先核对并停写",
 ODS_WRITER_PROOF_UNAVAILABLE:"暂时无法取得接入侧停写证明",
 ODS_REBUILD_DEPENDENCIES_REQUIRE_REVIEW:"存在视图、外键或其他约束，需专项迁移",
 ODS_REBUILD_EXTERNAL_DEPENDENCIES_OR_SIZE:"存在额外权限、触发器、索引、分区或超出单表规模限制",
 ODS_REBUILD_STABLE_KEY_REQUIRED:"需要保留同名主键及原id，不能自动更换身份键",
 ODS_REBUILD_LOSSLESS_CONVERSION_REQUIRED:"字段转换尚不能证明无损",
 ODS_REBUILD_ROW_LIMIT:"超过单表5万行限制，需专项迁移",
 ODS_REBUILD_NEW_FIELD_REQUIRES_MAPPING:"新增必填字段缺少确定的历史值",
};
export function OdsRebuildDialog({preparation:p,onClose,onChanged}:{preparation:OdsPreparation;onClose:()=>void;onChanged:()=>Promise<unknown>}){
 const activeDepartment=useContextStore(s=>s.activeDept),department=selectedModelingDepartment()||activeDepartment;
 const [preview,setPreview]=useState<OdsRebuildPreview|null>(null),[jobs,setJobs]=useState<OdsRebuildJob[]>([]);
 const [selected,setSelected]=useState(""),[busy,setBusy]=useState(false),[failure,setFailure]=useState("");
 const [target,setTarget]=useState(""),[ack,setAck]=useState(false),[range,setRange]=useState(false);
 const epoch=useRef(0),operation=useRef(crypto.randomUUID());
 const relation=p.databaseName+"."+p.schemaName+"."+p.tableName;
 const job=jobs.find(j=>j.id===selected)||jobs.find(j=>j.state==="ACTIVE")||null;
 const refresh=async(sequence:number)=>{
  const result=await listOdsRebuilds(p.modelSpecId);
  if(sequence!==epoch.current)return;
  setJobs(result);
  if(result.some(j=>j.state==="ACTIVE"))setPreview(null);
  else {const next=await inspectOdsRebuild(p.modelSpecId);if(sequence===epoch.current)setPreview(next);}
 };
 const load=async()=>{
  const sequence=++epoch.current;setBusy(true);setFailure("");
  try{await refresh(sequence);}catch(e){if(sequence===epoch.current)setFailure(normalizeModelingRequestFailure(e,"无法检查重建条件，请重试。").message);}
  finally{if(sequence===epoch.current)setBusy(false);}
 };
 useEffect(()=>{setPreview(null);setJobs([]);setSelected("");setTarget("");setAck(false);setRange(false);void load();return()=>{epoch.current++;};},[p.modelSpecId,department]);
 const act=async(action:string)=>{
  if(busy||target!==(job?.targetRelation||relation)||!ack)return;
  const sequence=++epoch.current;setBusy(true);setFailure("");
  try{
   let result:OdsRebuildJob;
   if(action==="START"){
    if(!preview?.checksum||preview.blockers.length)return;
    result=await startOdsRebuild(p.modelSpecId,{operationId:operation.current,fingerprint:preview.target.fingerprint,
     definitionChecksum:preview.target.definitionChecksum,snapshotChecksum:preview.checksum,snapshotRows:preview.rows,
     confirmedTarget:target,snapshotRecoveryAcknowledged:ack});
   }else{
    if(!job)return;
    result=await actOdsRebuild(p.modelSpecId,job,action,target,range);
   }
   if(sequence!==epoch.current)return;
   setSelected(result.id);setAck(false);setRange(false);
   await refresh(sequence);
   if(sequence===epoch.current)await onChanged();
  }catch(e){
   if(sequence===epoch.current){
    setFailure(normalizeModelingRequestFailure(e,"操作未完成，请查询并继续原作业，勿重复创建。").message);
    // Read-only reconciliation recovers a committed command even if its response was lost.
    try{await refresh(sequence);}catch{}
   }
  }finally{if(sequence===epoch.current)setBusy(false);}
 };
 const allowed=!busy&&ack&&target===(job?.targetRelation||relation);
 return <Modal title="贴源表重建与恢复" onClose={()=>{if(!busy)onClose();}} footer={<Button disabled={busy} onClick={onClose}>返回结构检查</Button>}>
  <div className="dmx-ods-dialog">
   <p>仅处理当前表。原表保留为恢复点；先暂停原任务和调度，核实所有写入已停止。每一步均需显式确认。</p>
   <p><strong>{relation}</strong></p>
   <div className="dmx-ods-dialog__actions">
    <Button disabled={busy} onClick={()=>void load()}>{busy?"处理中…":"重新查询条件和作业"}</Button>
   </div>
   {failure?<p className="dmx-ods-dialog__alert" role="alert">{failure}</p>:null}
   {jobs.length?<label className="dmx-ods-dialog__field"><span>最近作业</span><select value={job?.id||""} disabled={busy} onChange={e=>{setSelected(e.target.value);setAck(false);setRange(false);}}>
    <option value="">选择作业</option>{jobs.map(j=><option key={j.id} value={j.id}>{j.createdAt} · {STATE[j.state]} · {j.id}</option>)}
   </select></label>:null}
   {job?<section className="dmx-ods-dialog__section" aria-label="重建作业状态">
    <p>{STATE[job.state]} · {PHASE[job.phase]} · 作业 {job.id}</p>
    <p>恢复点：{job.backupTable||"原表尚未改名"}；快照 {job.rows} 行；摘要 <code>{job.checksum}</code>；受影响模型 {job.affectedModels} 个。</p>
    {job.errorCode?<p className="dmx-ods-dialog__alert" role="alert">上次操作未完成：{REASON[job.errorCode]||"请核对当前阶段与停写状态后继续"}（{job.errorCode}）</p>:null}
    {job.state==="ACTIVE"?<>
     <label className="dmx-ods-dialog__field"><span>完整目标表名</span><input value={target} onChange={e=>setTarget(e.target.value)} placeholder={job.targetRelation} maxLength={321} disabled={busy}/></label>
     <label className="dmx-ods-dialog__check"><input type="checkbox" checked={ack} disabled={busy} onChange={e=>setAck(e.target.checked)}/><span>已核对停写状态、恢复点和本次操作，保留原任务及增量位点</span></label>
     {job.phase==="REFILLED"?<label className="dmx-ods-dialog__check"><input type="checkbox" checked={range} disabled={busy} onChange={e=>setRange(e.target.checked)}/><span>已核对数据范围、来源更新时点及后续位点衔接</span></label>:null}
     <div className="dmx-ods-dialog__actions">
      {job.phase==="PLANNED"?<><Button disabled={!allowed} onClick={()=>void act("REBUILD")}>保留恢复点并重建结构</Button><Button disabled={!allowed} onClick={()=>void act("CANCEL")}>取消未执行的重建</Button></>:null}
      {job.phase==="REBUILT"?<Button disabled={!allowed} onClick={()=>void act("REFILL")}>从原表快照回填并核验</Button>:null}
      {job.phase==="REFILLED"?<Button disabled={!allowed||!range} onClick={()=>void act("COMPLETE")}>确认数据并结束重建</Button>:null}
      <Button disabled={!allowed} onClick={()=>void act("RESTORE")}>校验后恢复原表</Button>
     </div>
    </>:<p>此作业已结束。重新构建贴源表以取得新目标绑定，然后回到原接入任务核对位点并恢复；下游需重新构建。</p>}
    <ul>{job.notes.map(note=><li key={note}>{note}</li>)}</ul>
   </section>:null}
   {preview&&!job?<section className="dmx-ods-dialog__section" aria-label="重建条件">
    <p>原表快照：{preview.checksum===null?"尚未形成":preview.rows+" 行"}；影响 {preview.affectedModels} 个模型。</p>
    {preview.checksum?<p>快照摘要：<code>{preview.checksum}</code></p>:null}
    {preview.blockers.length?<ul>{preview.blockers.map(code=><li key={code}>{REASON[code]||"条件尚不满足，请核对"}（{code}）</li>)}</ul>:null}
    {preview.writers.tasks.length?<ul>{preview.writers.tasks.map(t=><li key={t.id}>{t.name} · {t.sourceType} · {t.status} · {t.idle?"无未结束执行":"仍有执行"}；<Link to={"/foundation/data-sources/access/"+encodeURIComponent(String(t.id))}>前往原接入任务核对</Link>（任务 {t.id}）</li>)}</ul>:<p>没有可展示的已绑定任务；停写仍以服务端核验为准。</p>}
    <ul>{preview.notes.map(note=><li key={note}>{note}</li>)}</ul>
    <label className="dmx-ods-dialog__field"><span>完整目标表名</span><input value={target} onChange={e=>setTarget(e.target.value)} placeholder={relation} maxLength={321} disabled={busy}/></label>
    <label className="dmx-ods-dialog__check"><input type="checkbox" checked={ack} disabled={busy} onChange={e=>setAck(e.target.checked)}/><span>我确认原表快照覆盖本次恢复范围，理解这不会重新拉取来源或重置增量位点</span></label>
    <div className="dmx-ods-dialog__actions">
     <Button disabled={!allowed||preview.blockers.length>0||!preview.checksum} onClick={()=>void act("START")}>登记本表重建与停写保护</Button>
    </div>
   </section>:null}
  </div>
 </Modal>;
}
