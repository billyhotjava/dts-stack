# S4：图形加工与模型脚本

归属：[F1协议差距界面补齐与评审](../../README.md)。状态：IN_PROGRESS；负责人：待确认。  
场景：开发人员在已有建模工作区配置算子、脚本及输出结果。

## 范围和观察结果

按业务入口查看本Story的静态页面，走通主要控件和反馈；所有数据均为示例，无真实后台交互。

正常、空数据、加载、禁用、错误、权限与成功状态由评审工具条切换。字段和审批口径不明时，在共同评审记录中保留待决问题。

## Task

| Task | 原事项 | Jira | 内容 | 本期性质 | 状态 |
|---|---|---|---|---|---|
| [T01](T01-PG-016.md) | PG-016 | [S10DC-262](https://jira.yuzhicloud.com/browse/S10DC-262) | 补齐并验收图形化数据加工的输入组件 | 界面设计 | IN_PROGRESS |
| [T02](T02-PG-017.md) | PG-017 | [S10DC-263](https://jira.yuzhicloud.com/browse/S10DC-263) | 补齐并验收图形化数据加工的输出组件 | 界面设计 | IN_PROGRESS |
| [T03](T03-PG-018.md) | PG-018 | [S10DC-264](https://jira.yuzhicloud.com/browse/S10DC-264) | 补齐并验收图形化数据加工的查询组件 | 界面设计 | IN_PROGRESS |
| [T04](T04-PG-019.md) | PG-019 | [S10DC-265](https://jira.yuzhicloud.com/browse/S10DC-265) | 补齐并验收图形化数据加工的转换组件 | 界面设计 | IN_PROGRESS |
| [T05](T05-PG-020.md) | PG-020 | [S10DC-266](https://jira.yuzhicloud.com/browse/S10DC-266) | 补齐并验收图形化数据加工的去重组件 | 界面设计 | IN_PROGRESS |
| [T06](T06-PG-021.md) | PG-021 | [S10DC-267](https://jira.yuzhicloud.com/browse/S10DC-267) | 补齐并验收图形化数据加工的合并组件 | 界面设计 | IN_PROGRESS |
| [T07](T07-PG-022.md) | PG-022 | [S10DC-268](https://jira.yuzhicloud.com/browse/S10DC-268) | 补齐并验收图形化数据加工的拆分组件 | 界面设计 | IN_PROGRESS |
| [T08](T08-PG-023.md) | PG-023 | [S10DC-269](https://jira.yuzhicloud.com/browse/S10DC-269) | 补齐并验收图形化数据加工的过滤组件 | 界面设计 | IN_PROGRESS |
| [T09](T09-PG-024.md) | PG-024 | [S10DC-270](https://jira.yuzhicloud.com/browse/S10DC-270) | 补齐并验收图形化数据加工的连接组件 | 界面设计 | IN_PROGRESS |
| [T10](T10-PG-025.md) | PG-025 | [S10DC-271](https://jira.yuzhicloud.com/browse/S10DC-271) | 补齐并验收图形化数据加工的统计组件 | 界面设计 | IN_PROGRESS |
| [T11](T11-PG-026.md) | PG-026 | [S10DC-272](https://jira.yuzhicloud.com/browse/S10DC-272) | 补齐并验收图形化数据加工的排序组件 | 界面设计 | IN_PROGRESS |
| [T12](T12-PG-027.md) | PG-027 | [S10DC-273](https://jira.yuzhicloud.com/browse/S10DC-273) | 补齐并验收图形化数据加工的批量加载组件 | 界面设计 | IN_PROGRESS |
| [T13](T13-PG-028.md) | PG-028 | [S10DC-274](https://jira.yuzhicloud.com/browse/S10DC-274) | 脚本任务必须真实执行并返回结果 | 界面设计 | IN_PROGRESS |
| [T14](T14-PG-030.md) | PG-030 | [S10DC-276](https://jira.yuzhicloud.com/browse/S10DC-276) | 验收数据规则匹配模型后的清洗执行 | 界面设计 | IN_PROGRESS |
| [T15](T15-PG-078.md) | PG-078 | [S10DC-324](https://jira.yuzhicloud.com/browse/S10DC-324) | 验收无需编程的模型、工作流和权限配置 | 现有界面走查 | IN_PROGRESS |
| [T16](T16-PG-104.md) | PG-104 | [S10DC-350](https://jira.yuzhicloud.com/browse/S10DC-350) | 完成数仓分层及逻辑物理模型的正式成果验收 | 现有界面走查 | IN_PROGRESS |
| [T17](T17-PG-120.md) | PG-120 | [S10DC-366](https://jira.yuzhicloud.com/browse/S10DC-366) | 验收提供ETL工具或服务 | 现有界面走查 | IN_PROGRESS |
| [T18](T18-PG-122.md) | PG-122 | [S10DC-368](https://jira.yuzhicloud.com/browse/S10DC-368) | 验收模型定义管理、导入及关联关系维护 | 现有界面走查 | IN_PROGRESS |

## 完成标准

本Story的界面、入口、字段、权限反馈及下一步操作经过共同评审；本期没有后台实现。静态点击成功不等于原Jira已经完成，也不自动代表Feature整体完成。

## ETL/ELT与现有实现复核（2026-11-14）

已有字段映射、类型转换、过滤、INNER/LEFT、分组统计、按键去重与SQL/dbt执行基础，不应把PG-016～027一概描述成零实现；但原12项图形配置到实际结果的验收仍未完成。去重保留规则、最终排序、合并/条件拆分及脚本真实运行存在需要独立补齐的内容。

详见[16项PG逐项现状与差距](../../../F2-数据集成完善与稳定性治理/assets/etl-elt-capability-gap-20261114.md)；实现与取证任务由[F2/S13](../../../F2-数据集成完善与稳定性治理/stories/S13-图形加工与ETL服务衔接/README.md)承接，模型内部代码仍由模型负责人维护。本Story及18项原Task状态、PG和Jira标识不变。

ETL/ELT描述处理位置，不能与图形化/无代码能力混为一谈；采用ELT不删除PG-120工具/服务、PG-028真实脚本、PG-030规则清洗或其余图形组件的验收。当前仍只完成静态评审内容，产品执行未验收。

2026-11-14：模型版本与模块解耦的正式能力统一归入[F3](../../../F3-数据建模完善与模块解耦/README.md)，不在本Story重复新增产品Task。原18项和Jira状态保留；交互补入本Feature原工作台，见[模型复核说明](../../assets/modeling-lifecycle-review-20261114.md)。
