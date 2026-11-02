import type {ModelingRelationshipGraphNode} from "@/api/services/modelingRelationshipGraphService";
import {Button,Modal} from "./PrototypePrimitives";
/** Shows only server-returned reference identity. It never substitutes a current standard for its pinned revision. */
export function RelationshipReferenceDialog({node,onClose}:{node:ModelingRelationshipGraphNode;onClose:()=>void}){
 let id="",version="",kind="";
 try{
  const route=new URL(node.route||"","http://dts.local");
  if(route.origin==="http://dts.local"){
   id=route.searchParams.get("assetId")||"";
   version=route.searchParams.get("version")||route.searchParams.get("revision")||"";
   kind=route.searchParams.get("assetKind")||"";
  }
 }catch{}
 const label=kind==="referenceCode"?"代码集":kind==="measurementUnit"?"计量单位":"数据标准";
 return <Modal title={label+"引用"} onClose={onClose} footer={<Button onClick={onClose}>返回当前关系图</Button>}>
  <dl><dt>名称</dt><dd>{node.label}</dd><dt>对象标识</dt><dd>{id||node.id}</dd><dt>绑定版本</dt><dd>{version||"服务端未提供"}</dd></dl>
  <p>这是当前模型关系中记录的引用。历史版本内容未由此接口提供，不能用当前标准的内容替代，也不会自动改绑模型。</p>
 </Modal>;
}
