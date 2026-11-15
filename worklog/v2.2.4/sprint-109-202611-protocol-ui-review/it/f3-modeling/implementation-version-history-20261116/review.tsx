import React, {useState} from "react";
import {createRoot} from "react-dom/client";
import {ModelDefinitionHistory} from "/opt/prod/s10/v2.2.4/source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelDefinitionHistory";
import "/opt/prod/s10/v2.2.4/source/dts-platform-webapp/src/pages/data-modeling/prototype/modeling-workbench.css";
function Review(){
 const [id,setId]=useState("model-a"),[opened,setOpened]=useState(0);
 return <main className="dmx-app"><h1>设计版本 · 组件兼容验证</h1>
 <p>固定接口样例；使用本轮产品组件，未连接业务后台。</p>
 <button id="normal" onClick={()=>setId("model-a")}>正常样例</button>
 <button id="error" onClick={()=>setId("model-error")}>错误样例</button>
 <ModelDefinitionHistory modelId={id} onOpenRevision={setOpened}/>
 <output aria-label="打开的设计版本">{opened ? "已打开 r"+opened : ""}</output></main>;
}
createRoot(document.getElementById("root")!).render(<Review/>);
