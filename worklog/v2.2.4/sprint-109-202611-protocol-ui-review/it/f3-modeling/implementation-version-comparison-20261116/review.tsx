import React, {useState} from "react";
import {createRoot} from "react-dom/client";
import {ModelWorkbenchDialog} from "/opt/prod/s10/v2.2.4/source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelWorkbenchDialog";
import "/opt/prod/s10/v2.2.4/source/dts-platform-webapp/src/pages/data-modeling/data-modeling.css";
import "/opt/prod/s10/v2.2.4/source/dts-platform-webapp/src/pages/data-modeling/prototype/modeling-workbench.css";
function Review(){
 const [opened,setOpened]=useState(0);
 const model={id:"model-a",name:"dwd_project_payment",revision:3,status:"DRAFT"};
 return <main className="dmx-workbench-page"><h1>版本弹窗 · 组件兼容验证</h1>
 <p>固定接口样例；使用实际版本弹窗，未连接业务后台。</p>
 <ModelWorkbenchDialog dialog="versions" model={model as never} canMaintain={false} onClose={()=>{}} onOpenRevision={setOpened}/>
 <output aria-label="打开的设计版本">{opened ? "已打开 r"+opened : ""}</output></main>;
}
createRoot(document.getElementById("root")!).render(<Review/>);
