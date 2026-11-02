import api from "@/api/apiClient";
import type {OdsPreparation} from "./odsPreparationApi";
export type OdsWriter={id:number;name:string;sourceType:string;status:string;scheduled:boolean;dagId?:string;idle:boolean};
export type OdsRebuildPreview={target:OdsPreparation;rows:number;checksum:string|null;affectedModels:number;
 writers:{quiescent:boolean;tasks:OdsWriter[];blockers:string[]};blockers:string[];notes:string[]};
export type OdsRebuildJob={id:string;modelSpecId:string;state:"ACTIVE"|"COMPLETED"|"CANCELLED"|"RESTORED";
 phase:"PLANNED"|"REBUILT"|"REFILLED";targetRelation:string;fingerprint:string;backupTable?:string;rows:number;
 checksum:string;affectedModels:number;errorCode?:string;leaseUntil?:string;createdAt:string;notes:string[]};
const path=(id:string)=>"/modeling/model-specs/"+encodeURIComponent(id)+"/ods-rebuild";
export const inspectOdsRebuild=(model:string)=>api.get<OdsRebuildPreview>({url:path(model)+"/preview",_skipErrorToast:true} as any);
export const listOdsRebuilds=(model:string)=>api.get<OdsRebuildJob[]>({url:path(model),_skipErrorToast:true} as any);
export const startOdsRebuild=(model:string,data:{operationId:string;fingerprint:string;definitionChecksum:string;
 snapshotChecksum:string;snapshotRows:number;confirmedTarget:string;snapshotRecoveryAcknowledged:boolean})=>
 api.post<OdsRebuildJob>({url:path(model),data,_skipErrorToast:true} as any);
export const actOdsRebuild=(model:string,job:OdsRebuildJob,action:string,target:string,businessRangeConfirmed:boolean)=>
 api.post<OdsRebuildJob>({url:path(model)+"/"+encodeURIComponent(job.id)+"/"+encodeURIComponent(action),
 data:{confirmedTarget:target,fingerprint:job.fingerprint,snapshotChecksum:job.checksum,businessRangeConfirmed},_skipErrorToast:true} as any);
