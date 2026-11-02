import {getModelImplementationCapabilities} from "@/api/modelImplementationApi";
import {listDimensionDefinitions} from "@/api/dimensionDefinitionApi";
import {listDataMarts} from "@/api/dataMartApi";
import {listSubjectDomains} from "@/api/subjectDomainApi";
import {listPlanningCatalogDomains} from "./planningCatalogDomainService";
import type {ModelWorkbenchContext} from "./modelWorkbenchService";
/** Definition imports need catalogs, never a live target DB, source inventory or ingestion task. */
export async function loadMetadataDefinitionContext(){
 const [capabilities,domains,dimensions,marts,subjects]=await Promise.allSettled([
  getModelImplementationCapabilities(),listPlanningCatalogDomains(),listDimensionDefinitions({limit:100}),listDataMarts({limit:100}),listSubjectDomains({limit:100})
 ]);
 if(capabilities.status==="rejected")throw new Error("模型类型能力读取失败，请重试");
 const warnings=[["数据域",domains],["维度定义",dimensions],["数据集市",marts],["分析主题",subjects]].filter(([,r])=>(r as PromiseSettledResult<unknown>).status==="rejected").map(([name])=>name+"目录读取失败；对应引用须先处理，其他模型可继续。");
 const context:ModelWorkbenchContext={planId:"",models:[],standards:[],warehouseLayers:[],sources:[],
  implementationCapabilities:capabilities.value,domains:domains.status==="fulfilled"?domains.value:[],
  dimensions:dimensions.status==="fulfilled"?dimensions.value:[],dataMarts:marts.status==="fulfilled"?marts.value:[],subjectDomains:subjects.status==="fulfilled"?subjects.value:[]};
 return {context,warnings};
}
