import {createContext,lazy,Suspense,useContext,useRef,useState,type ReactNode} from "react";
import {dataArchitectureRoute,resolveDataArchitectureView} from "@/pages/data-architecture/navigation";
import {resolveDataModelingRoute} from "../navigation";
import {Button,Modal,RequestState} from "./PrototypePrimitives";
import {normalizeModelingRequestFailure} from "./services/planningProjectionService";
const Planning=lazy(()=>import("./PlanningPage").then(m=>({default:m.PlanningPage})));
const Standards=lazy(()=>import("./StandardsPage").then(m=>({default:m.StandardsPage})));
type Request={area:"planning"|"standards";view:string;fieldName?:string};
const Context=createContext<((request:Request)=>void)|null>(null);
const PLANNING=[["business-domains","分类与数据域"],["processes","业务过程"],["layers","分层职责"],["marts","集市与分析主题"]];
const STANDARDS=[["fields","字段标准"],["codes","标准代码"],["roots","词根"],["dictionary","命名词典"]];
export function ModelReferenceMaintenanceProvider({children,title,revision,active,onRefresh}:{
 children:ReactNode;title:string;revision?:number;active:boolean;onRefresh:()=>Promise<void>;
}){
 const [request,setRequest]=useState<Request|null>(null),[working,setWorking]=useState(false),[error,setError]=useState(""),[dirty,setDirty]=useState(false);
 const trigger=useRef<HTMLElement|null>(null);
 const open=(value:Request)=>{trigger.current=document.activeElement as HTMLElement;setRequest(value);setError("");setDirty(false);};
 const change=(view:string)=>{if(dirty&&!window.confirm("维护内容尚未保存，确认切换？"))return;setDirty(false);setRequest(p=>p?{...p,view}:null);};
 const close=async()=>{
  if(working||dirty&&!window.confirm("维护页面可能还有未保存内容，确认返回模型？"))return;
  setWorking(true);setError("");
  try{await onRefresh();setRequest(null);setDirty(false);setTimeout(()=>{if(trigger.current?.isConnected)trigger.current.focus();},0);}
  catch(e){setError(normalizeModelingRequestFailure(e,"候选刷新失败，模型输入仍保留。").message);}
  finally{setWorking(false);}
 };
 return <Context.Provider value={open}>{children}
  {request&&active?<Modal wide title={request.area==="planning"?"维护数仓规划":"维护字段标准"} onClose={()=>void close()} footer={<Button disabled={working} primary onClick={()=>void close()}>{working?"正在刷新候选…":"返回模型并刷新候选"}</Button>}>
   <p>返回位置：{title||"新建模型"}{revision?" · r"+revision:""}{request.fieldName?" · 字段 "+request.fieldName:""}</p>
   <nav aria-label="维护目录">{(request.area==="planning"?PLANNING:STANDARDS).map(([view,label])=><Button key={view} disabled={working} onClick={()=>change(view)}>{label}</Button>)}</nav>
   {error?<p role="alert">{error}</p>:null}
   <div onChange={()=>setDirty(true)}><Suspense fallback={<RequestState kind="loading" title="正在打开维护页面"/>}>
    {request.area==="planning"?<Planning key={request.view} surface="architecture" route={dataArchitectureRoute(resolveDataArchitectureView(request.view))}/>:<Standards key={request.view} route={resolveDataModelingRoute("/data-modeling/standards/"+request.view)} authorizationPath={"/data-modeling/standards/"+request.view}/>}
   </Suspense></div>
  </Modal>:null}
 </Context.Provider>;
}
export function ModelReferenceMaintenanceButton({
	area = "planning",
	fieldName,
	menuStyle = false,
}: {
	area?: "planning" | "standards";
	fieldName?: string;
	menuStyle?: boolean;
}) {
	const open = useContext(Context);
	if (!open) return null;
	return (
		<Button
			className={menuStyle ? "dmx-more-menu__item" : undefined}
			data-model-menu-close={menuStyle || undefined}
			type={menuStyle ? undefined : "link"}
			onClick={() => open({ area, view: area === "planning" ? "business-domains" : "fields", fieldName })}
		>
			{menuStyle ? (
				<svg aria-hidden="true" viewBox="0 0 16 16" width="14" height="14" fill="none">
					<rect x="2.5" y="2.8" width="4.5" height="4.5" rx="1" stroke="currentColor" strokeWidth="1.3" />
					<rect x="9" y="2.8" width="4.5" height="4.5" rx="1" stroke="currentColor" strokeWidth="1.3" />
					<rect x="2.5" y="9.2" width="4.5" height="4.5" rx="1" stroke="currentColor" strokeWidth="1.3" />
					<path d="M11.2 9.4v4M9.2 11.4h4" stroke="currentColor" strokeWidth="1.3" strokeLinecap="round" />
				</svg>
			) : null}
			<span>{area === "planning" ? "维护规划与刷新候选" : "维护字段标准"}</span>
		</Button>
	);
}
