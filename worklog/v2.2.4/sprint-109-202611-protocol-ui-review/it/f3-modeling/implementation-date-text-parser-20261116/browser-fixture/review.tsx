import React,{useState} from "react";
import {createRoot} from "react-dom/client";
import {ModelFieldCleaning} from "/opt/prod/s10/v2.2.4/source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelFieldCleaning";
import {fieldExpressionIssue,fieldExpressionsFromSettings} from "/opt/prod/s10/v2.2.4/source/dts-platform-webapp/src/pages/data-modeling/prototype/services/modelFieldExpressions";
import "/opt/prod/s10/v2.2.4/source/dts-platform-webapp/src/pages/data-modeling/data-modeling.css";
import "/opt/prod/s10/v2.2.4/source/dts-platform-webapp/src/pages/data-modeling/prototype/modeling-workbench.css";
const q=new URLSearchParams(location.search);
const funcs=[
 {code:"TRIM",label:"去除两端空格",argumentCount:1},{code:"EMPTY_TO_NULL",label:"空字符串转空值",argumentCount:1},
 {code:"UPPER",label:"转大写",argumentCount:1},{code:"LOWER",label:"转小写",argumentCount:1},
 {code:"COALESCE",label:"空值填入指定文本",argumentCount:2},
 {code:"PARSE_DATE",label:"日期文本解析",argumentCount:2,formatOptions:q.has("compact")?["YYYYMMDD"]:["AUTO_YMD","YYYY-MM-DD","YYYY/MM/DD","YYYYMMDD"]},
].filter(f=>!q.has("nodate")||f.code!=="PARSE_DATE");
const initial:any={
 fields:[{name:"business_date",dataType:"DATE",nullable:true,role:"ATTRIBUTE"}],aggregations:[],
 implementationInputMode:"PHYSICAL_ASSET",casts:{},
 fieldMappings:[{sourceField:"src_0.business_date",targetField:"business_date"}],
 fieldExpressions:{version:1,fields:[{targetField:"business_date",expression:{kind:"CALL",function:"PARSE_DATE",
 arguments:[{kind:"CALL",function:"TRIM",arguments:[{kind:"INPUT"}]},{kind:"LITERAL",value:q.get("format")||(q.has("compact")?"YYYYMMDD":"AUTO_YMD")}]}}]},
};
import "/opt/prod/s10/v2.2.4/source/dts-platform-webapp/src/pages/data-modeling/prototype/model-processing-flow.css";
function Review(){
 const [draft,setDraft]=useState(initial);
 return <main className="dmx-workbench-page"><h1>字段清洗 · 组件兼容验证</h1>
 <p>固定能力样本，使用实际产品组件与样式；未连接业务后台。</p>
 <section className="dmx-workbench-editor">
 <div className="dmx-visual-transform__table-wrap"><table className="dmx-visual-transform__table"><thead><tr><th>目标字段</th><th>来源字段</th><th>类型转换</th><th>字段清洗</th><th>去重键</th><th>分组字段</th><th>聚合</th><th>聚合来源</th></tr></thead>
 <tbody><tr><td><strong>business_date</strong><small>{draft.fields[0].dataType}</small></td><td>src_0.business_date</td><td>不转换</td><td><ModelFieldCleaning draft={draft}
 fieldName="business_date" capabilities={{settingKeys:["fieldExpressions"],fieldExpressionFunctions:funcs} as never} onChange={setDraft}/></td><td>否</td><td>否</td><td>无</td><td>—</td></tr></tbody></table></div>
 </section>
 <section aria-label="验证工具"><h2>验证工具（不属于产品页面）</h2>
 <label>验证用目标类型<select aria-label="验证用目标类型" value={draft.fields[0].dataType}
 onChange={e=>setDraft({...draft,fields:[{...draft.fields[0],dataType:e.target.value}]})}>
 <option>DATE</option><option>STRING</option><option>BIGINT</option><option>TIMESTAMP</option><option>timestamptz</option></select></label>
 <button onClick={()=>setDraft({...draft,fieldExpressions:fieldExpressionsFromSettings({fieldExpressions:draft.fieldExpressions})})}>重开当前配置（验证操作）</button>
 <output aria-label="本地配置检查">{fieldExpressionIssue(draft)||"未发现配置格式问题；未做后端保存或数据校验。"}</output>
 <details><summary>查看验证配置</summary><pre id="configuration">{JSON.stringify(draft,null,2)}</pre></details>
 </section></main>;
}
createRoot(document.getElementById("root")!).render(<Review/>);
