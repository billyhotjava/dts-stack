import api from "./apiClient";
import type {ModelSpecField,ModelSpecRevisionRef,ModelSpecStandardBinding,ModelSpecType,ModelSpecView} from "@/features/modeling/contracts/modelSpecV2Contract";
export type ModelMetadataRow={
 modelKey:string;name:string;modelType:ModelSpecType;warehouseLayerCode:string;physicalName:string;domainId:string;
 businessProcessId:string;dataMartId:string;subjectDomainId:string;dimensionDefinitionId:string;dimensionRevision:number|null;
 description:string;grainStatement:string;factShape:string;timeSemanticsType:string;timeFields:string[];consumptionScenario:string;
 fields:ModelSpecField[];standardBindings:ModelSpecStandardBinding[];dependsOn:ModelSpecRevisionRef[];dimensionRefs:ModelSpecRevisionRef[];
 metricRefs:{metricId:string;version:number}[];
};
export type ModelMetadataPreview={schemaVersion:1;sourceChecksum:string;sheetNames:string[];selectedSheet:string;models:ModelMetadataRow[];recognizedFields:ModelSpecField[];notes:string[];operationIds:Record<string,string>};
export type ModelMetadataSelection={modelSpecId:string;revision:number;checksum:string};
const resource="/modeling/model-metadata";
export const inspectModelMetadataFile=(file:File,mode:"MODELS"|"FIELDS",classification:string,sheetIndex=0,headerRow=1)=>{
 const data=new FormData();data.append("file",file);data.append("mode",mode);data.append("classification",classification);data.append("sheetIndex",String(sheetIndex));data.append("headerRow",String(headerRow));
 return api.post<{preview:Omit<ModelMetadataPreview,"operationIds">;operations:Record<string,string>}>({url:resource+"/inspect",data,timeout:20000,_skipErrorToast:true} as any).then(result=>({...result.preview,operationIds:result.operations}));
};
export const downloadModelMetadataTemplate=()=>api.get<Blob>({url:resource+"/template",responseType:"blob",timeout:20000,_skipErrorToast:true} as any);
export const exportModelMetadata=(models:ModelMetadataSelection[])=>api.post<Blob>({url:resource+"/export",data:{models},responseType:"blob",timeout:30000,_skipErrorToast:true} as any);
export function saveModelMetadataDownload(blob:Blob,name:string){
 if(!(blob instanceof Blob)||!blob.size||blob.type.includes("json"))throw new Error("下载内容无效，请重试");
 const url=URL.createObjectURL(blob),link=document.createElement("a");link.href=url;link.download=name;document.body.append(link);link.click();link.remove();setTimeout(()=>URL.revokeObjectURL(url),1000);
}

export const findModelMetadataOperation=(id:string)=>api.get<ModelSpecView|null>({url:"/modeling/model-specs/draft-operations/definition/"+encodeURIComponent(id),_skipErrorToast:true} as any);
