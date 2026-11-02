# 历史前端扫描失败跟进

基线扫描：778通过、15失败、5跳过、3套件未启动。以下逐项登记；当前审查修复未复验，不以历史通过数宣称全量通过。

| ID | 套件/用例 | 归因与处理 | 状态 |
|---|---|---|---|
| F2-QA-01 | FAIL  src/features/modeling/contracts/modelSpecV2Contract.test.ts [ src/features/modeling/contracts/modelSpecV2Contract.test.ts ] | 既有测试入口/环境问题；补 Vitest 套件或浏览器环境，不删除断言 | 待集中复验 |
| F2-QA-02 | FAIL  src/pages/data-modeling/prototype/useDataModelingMenuGrant.test.ts [ src/pages/data-modeling/prototype/useDataModelingMenuGrant.test.ts ] | 既有测试入口/环境问题；补 Vitest 套件或浏览器环境，不删除断言 | 待集中复验 |
| F2-QA-03 | FAIL  src/pages/data-modeling/prototype/services/indicatorDefinitionBindingService.test.ts [ src/pages/data-modeling/prototype/services/indicatorDefinitionBindingService.test.ts ] | 既有测试入口/环境问题；补 Vitest 套件或浏览器环境，不删除断言 | 待集中复验 |
| F2-QA-04 | FAIL  src/pages/data-modeling/prototypeReplacement.source-contract.test.ts > prototype-owned data modeling frontend > integrates the approved editor contract into the workbench orchestrator | 本次工作台拆分改变源码位置；核对行为后更新责任位置断言 | 待集中复验 |
| F2-QA-05 | FAIL  src/pages/data-modeling/prototypeReplacement.source-contract.test.ts > prototype-owned data modeling frontend > connects production pages to canonical owners and keeps unsupported actions disabled | 本次工作台拆分改变源码位置；核对行为后更新责任位置断言 | 待集中复验 |
| F2-QA-06 | FAIL  src/pages/data-modeling/prototype/AdvancedDbtWorkspace.test.tsx > AdvancedDbtWorkspace unified authoring view > keeps system dependencies immutable and uses the shared lifecycle callbacks | 代码编辑校验链缺陷已在检查点修正，待统一回归 | 待集中复验 |
| F2-QA-07 | FAIL  src/pages/data-modeling/prototype/AdvancedDbtWorkspace.test.tsx > AdvancedDbtWorkspace unified authoring view > shows projection diagnostics and blocks commit while the shared model snapshot is invalid | 代码编辑校验链缺陷已在检查点修正，待统一回归 | 待集中复验 |
| F2-QA-08 | FAIL  src/pages/data-modeling/prototype/DataModelingSurface.layout.source-contract.test.ts > data-modeling natural-height layout contract > lets every route-level workspace grow with its content | 已有文件失败，待基线与当前实现对比确认归因；不得直接跳过 | 待集中复验 |
| F2-QA-09 | FAIL  src/pages/data-modeling/prototype/ReverseModelingInspectionSteps.test.ts > reverse modeling preview readiness > names every unmet prerequisite instead of only disabling the button | 已有文件失败，待基线与当前实现对比确认归因；不得直接跳过 | 待集中复验 |
| F2-QA-10 | FAIL  src/pages/data-modeling/prototype/ReverseModelingUnboundImport.test.ts > unbound model draft import > continues to require a plan and explicit field classification | 已有文件失败，待基线与当前实现对比确认归因；不得直接跳过 | 待集中复验 |
| F2-QA-11 | FAIL  src/pages/data-modeling/prototype/Sprint91DualMode.source-contract.test.ts > Sprint-92 unified authoring source contracts > keeps one canonical view query and removes the duplicate advanced toolbar entry | 本次工作台拆分改变源码位置；核对行为后更新责任位置断言 | 待集中复验 |
| F2-QA-12 | FAIL  src/pages/data-modeling/prototype/Sprint91DualMode.source-contract.test.ts > Sprint-92 unified authoring source contracts > presents one ordered model workflow and moves inspection actions out of the primary lane | 本次工作台拆分改变源码位置；核对行为后更新责任位置断言 | 待集中复验 |
| F2-QA-13 | FAIL  src/pages/data-modeling/prototype/Sprint91DualMode.source-contract.test.ts > Sprint-92 unified authoring source contracts > replaces the consumed authoring draft with authoritative context after commit | 本次工作台拆分改变源码位置；核对行为后更新责任位置断言 | 待集中复验 |
| F2-QA-14 | FAIL  src/pages/data-modeling/prototype/Sprint91DualMode.source-contract.test.ts > Sprint-92 unified authoring source contracts > reloads the authoring session explicitly and keeps request failures in one display lane | 本次工作台拆分改变源码位置；核对行为后更新责任位置断言 | 待集中复验 |
| F2-QA-15 | FAIL  src/pages/data-modeling/prototype/Sprint91DualMode.source-contract.test.ts > retains code-owned visual reference and saves changes before switching views | 本次工作台拆分改变源码位置；核对行为后更新责任位置断言 | 待集中复验 |
| F2-QA-16 | FAIL  src/pages/data-modeling/prototype/modifierIndicator.source-contract.test.ts > modifier indicator capability contract > uses the governance indicator owner without atomic calculation controls | 已有文件失败，待基线与当前实现对比确认归因；不得直接跳过 | 待集中复验 |
| F2-QA-17 | FAIL  src/pages/data-modeling/prototype/services/modelWorkbenchBusinessProcess.test.ts > FACT business-process context > starts empty and blocks a FACT draft until a stable process is resolved | 草稿阶段允许缺归属；保留提交/构建严格门禁，更新阶段断言 | 待集中复验 |
| F2-QA-18 | FAIL  src/pages/data-modeling/prototype/services/planningContextPolicyService.test.ts > business process selection > auto-selects and hides the only active confirmed process | 已有文件失败，待基线与当前实现对比确认归因；不得直接跳过 | 待集中复验 |

跟进归属：S3/T06、S4/T05、S5/T04；三类阶段分别记录源码修正、统一测试和真实页面验收。


## 本次处理结果

三套件入口已修正且正常运行；旧文案、源码责任位置、折叠字段区定位、显式选择数据域和分阶段校验已修正。第二轮全量仅余一处测试使用错误的草稿校验入口；随后该文件与ODS面板6项复验通过。历史清单继续保留追溯，结果以本轮摘要为准。5项既有跳过仍保留，不把它们写为PASS。
