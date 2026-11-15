import React,{useState} from "react";
import {createRoot} from "react-dom/client";
import {ConfigProvider} from "antd";
import zhCN from "antd/locale/zh_CN";
import {StandardDocumentsPanel} from "/opt/prod/s10/v2.2.4/source/dts-platform-webapp/src/pages/governance/StandardDocumentsPanel.tsx";
function Fixture(){const [canManage,setCanManage]=useState(true);return <ConfigProvider locale={zhCN}><div style={{padding:12,maxWidth:"100%",boxSizing:"border-box"}}><p>实际产品组件 · 固定测试数据</p><button id="readonly" onClick={()=>setCanManage(value=>!value)}>切换只读</button><StandardDocumentsPanel canManage={canManage}/></div></ConfigProvider>;}
createRoot(document.getElementById("root")!).render(<Fixture/>);
