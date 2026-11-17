import type {ModelMetadataRow} from "@/api/modelMetadataApi";
import {saveModelDraftOperation} from "@/api/modelSpecApi";
import {validateModelSpecUpdate} from "@/features/modeling/contracts/modelSpecV2Contract";
import {createCommandForDraft} from "./modelDraftCreateCommand";
import {emptyModelDraft,modelDraftToUpdateCommand,type ModelSpecDraft,type ModelWorkbenchContext} from "./modelWorkbenchService";
const KINDS={SOURCE:"source",DIMENSION:"dimension-table",FACT:"fact",SUMMARY:"summary",APPLICATION:"application"} as const;
export function metadataDraft(row:ModelMetadataRow,context:ModelWorkbenchContext):ModelSpecDraft{
 const draft=emptyModelDraft(KINDS[row.modelType],context) as ModelSpecDraft;
 return {...draft,name:row.name,description:row.description,domainId:row.domainId||"",businessProcessId:row.businessProcessId||"",
  dataMartId:row.dataMartId||"",subjectDomainId:row.subjectDomainId||"",physicalName:row.physicalName||"",warehouseLayerCode:row.warehouseLayerCode,
  dimensionDefinitionId:row.dimensionDefinitionId||"",fields:row.fields.map(f=>({...f})),standardBindings:row.standardBindings.map(b=>({...b})),
  dependsOn:row.dependsOn,dimensionRefs:row.dimensionRefs,grainStatement:row.grainStatement||"",factShape:row.factShape as ModelSpecDraft["factShape"],
  timeSemanticsType:row.timeSemanticsType as ModelSpecDraft["timeSemanticsType"],timeSemanticsFields:row.timeFields||[],consumptionScenario:row.consumptionScenario||""};
}
export async function applyMetadataDefinition(row:ModelMetadataRow,draft:ModelSpecDraft,context:ModelWorkbenchContext,ownerId:string){
 let command:Parameters<typeof saveModelDraftOperation>[0];
 try{
 const update={...modelDraftToUpdateCommand(draft),metricRefs:row.metricRefs};
 const issues=validateModelSpecUpdate(update).filter(i=>!(i.code==="MODEL_SPEC_PLAN_REQUIRED"&&!draft.planId)&&i.code!=="MODEL_SPEC_UPSTREAM_REQUIRED");
 if(issues.length)throw new Error(issues.slice(0,8).map(i=>i.field+"："+i.message).join("；"));
 const create=createCommandForDraft(draft,update,{ownerId,dimensionDefinitions:context.dimensions});
 command={create,modelSpec:update,implementation:null,saveMode:"DEFINITION_ONLY"};
 }catch(error){
  throw Object.assign(error instanceof Error?error:new Error(String(error)),{metadataRequestNotSent:true});
 }
 return saveModelDraftOperation(command);
}
