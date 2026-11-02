# 数仓规划整改

直接打开 [index.html](index.html)。本轮仅整改现有数仓规划页面及模型归属联动；原模型资料作为只读依据，不在这里启动全面数据治理建设。

## 当前优先范围

- **业务分类与数据域**：左侧业务分类导航，右侧仅列数据域；维护分类为辅助操作，保留现有父子关系。
- **业务过程**：按数据域筛选与维护；统一“英文缩写（过程编码）”字段说明，保留小写 processId 规则。
- **数仓分层**：保留现有系统分层；说明贴源、技术、维度、明细、汇总、应用职责与兼容存放。
- **数据集市与主题域**：集市详情内维护“分析主题（现主题域）”，展示所属集市与状态，旧入口定位原记录。
- **模型归属与逆向建模**：业务归属和分析用途分组；按类型配置过程、集市、主题，整包默认与显式差异一致。
- **规划维护与模型返回**：从模型维护规划后返回同一部门、模型与版本，刷新候选且保留未保存输入。

实施承接 Sprint108/F2/S4/T01，8 个规划场景见 [warehouse-planning-scope.json](warehouse-planning-scope.json)，当前全部 NOT_RUN。规则和字段以现有接口为准，页面方案、模型和任务状态不能代替正式构建、部署与验收。

## 后续内容移至 F3

业务术语 / 关键数据项、共享维度和主数据、指标标准、质量运营、责任与整改、来源 SLA、血缘和保留制度，统一移至 [Sprint108/F3 数据治理后续优化](../../../sprint108/features/F3-数据治理后续优化/README.md)。

F3 为 **DRAFT、待排期**，不占本轮数仓规划整改资源；仅登记后续范围，暂不拆开发 Story/Task。[后续设计 HTML](../../../sprint108/features/F3-数据治理后续优化/design.html) 和 [结构化候选清单](../../../sprint108/features/F3-数据治理后续优化/governance-operating-plan.json) 保留已写材料，供后续取用。原 [governance-operating-plan.json](governance-operating-plan.json) 仅保留迁移指引，不再作为本轮治理方案。

本次调整不迁移 F1 或既有 ODS 任务，不删除历史设计与测试记录。F2 的其他候选工作仍按其原状态管理；当前优先推进数仓规划整改。

## 基础资料

| 文件 | 用途 |
|---|---|
| [warehouse-planning-scope.json](warehouse-planning-scope.json) | 当前 6 项整改结果、8 个待执行验收场景与 F3 边界 |
| [business-categories-and-domains.json](business-categories-and-domains.json) | 1 个业务分类、7 个数据域 |
| [business-processes.json](business-processes.json) | 17 个过程；code 为规划键，processId 为页面英文缩写 / 列表过程编码 |
| [warehouse-layers.json](warehouse-layers.json) | 6 个当前系统分层及业务职责 |
| [data-marts.json](data-marts.json) | 4 个数据集市 |
| [subject-domains.json](subject-domains.json) | 15 个主题；界面建议名为“分析主题”，现有记录身份不变 |
| [governance-inventory.json](governance-inventory.json) | 原 128 节点 / 99 业务模型字典与包哈希；仅作已有资产依据 |
| [governance-review.json](governance-review.json) | 本次数仓规划与 F3 分流的文档检查结果 |

清单保持 TEST_BASELINE_NOT_APPLIED，真实记录、部门、权限与 ID 需现场映射；本轮不创建现场规划记录。当前四个 ZIP、19 张 ODS、19 份接入 Excel 与 19 张当前屏仍以 [content-index.json](../06-delivery/content-index.json)、[delivery-manifest.json](../06-delivery/delivery-manifest.json) 为准，未修改包、SQL、数据或大屏。

模型字典作为 HTML 的可展开附录保留。文档正文离线可读，外部资料链接为可选参考。旧版完整治理文档及复核结果可从提交 764ebd29c 追溯，不能套用于调整后的页面或程序验收。

## 本次文档检查

主方案与 F3 候选设计各 8 章，相对链接有效；主方案的模型附录默认折叠，可展开检索。Chrome156 检查两份文档的往返、1366/768/390宽度排版和打印，无脚本错误或外部资源请求。

Sprint 当前登记为 3 Feature（含候选 F3）、11 Story、54 Task；F3 不新增 Story/Task，F1/F2 原状态保持。以上仅为范围与阅读检查，PLAN-TC01–TC08 仍 NOT_RUN。
