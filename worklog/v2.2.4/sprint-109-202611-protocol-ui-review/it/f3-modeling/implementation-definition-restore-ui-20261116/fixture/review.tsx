import React,{useState} from "react";
import {createRoot} from "react-dom/client";
import {ModelWorkbenchDialog} from "/opt/prod/s10/v2.2.4/source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelWorkbenchDialog";
import "/opt/prod/s10/v2.2.4/source/dts-platform-webapp/src/pages/data-modeling/data-modeling.css";
import "/opt/prod/s10/v2.2.4/source/dts-platform-webapp/src/pages/data-modeling/prototype/modeling-workbench.css";
function Review(){
 const p=new URLSearchParams(location.search),[opened,setOpened]=useState(0),[current,setCurrent]=useState(0),[closed,setClosed]=useState(false);
 const model={id:"model-a",name:"dwd_project_payment",revision:4,checksum:"4".repeat(64),status:"DRAFT"};
 return <main className="dmx-workbench-page"><h1>历史设计恢复 · 组件兼容验证</h1>
 <p>固定接口样例；使用实际产品组件，未连接业务后台。</p>
 {closed?<p>弹窗已关闭</p>:<ModelWorkbenchDialog dialog="versions" model={model as never}
 definitionReadOnly={p.has("readonly")} canMaintain={!p.has("readonly")}
 restoreBlockedReason={p.has("dirty")?"请先保存或放弃工作台中尚未保存的修改。":undefined}
 onClose={()=>setClosed(true)} onOpenRevision={setOpened} onOpenCurrent={()=>setCurrent(x=>x+1)}/>}
 <output aria-label="打开的设计版本">{opened?"已打开 r"+opened:""}</output>
 <output aria-label="打开当前设计次数">{current}</output>
 </main>;
}
createRoot(document.getElementById("root")!).render(<Review/>);
