# S5：资产元数据与生命周期

归属：[F1协议差距界面补齐与评审](../../README.md)。状态：IN_PROGRESS；负责人：待确认。  
场景：治理人员查看资产、审批元数据、维护生命周期及数据权限。

## 范围和观察结果

按业务入口查看本Story的静态页面，走通主要控件和反馈；所有数据均为示例，无真实后台交互。

正常、空数据、加载、禁用、错误、权限与成功状态由评审工具条切换。字段和审批口径不明时，在共同评审记录中保留待决问题。

## Task

| Task | 原事项 | Jira | 内容 | 本期性质 | 状态 |
|---|---|---|---|---|---|
| [T01](T01-PG-032.md) | PG-032 | [S10DC-278](https://jira.yuzhicloud.com/browse/S10DC-278) | 元数据采集结果经审批发布后生效 | 界面设计 | IN_PROGRESS |
| [T02](T02-PG-033.md) | PG-033 | [S10DC-279](https://jira.yuzhicloud.com/browse/S10DC-279) | 生命周期六阶段操作须符合审批要求 | 界面设计 | IN_PROGRESS |
| [T03](T03-PG-034.md) | PG-034 | [S10DC-280](https://jira.yuzhicloud.com/browse/S10DC-280) | 共享数据量统计须关联真实共享对象 | 界面设计 | IN_PROGRESS |
| [T04](T04-PG-035.md) | PG-035 | [S10DC-281](https://jira.yuzhicloud.com/browse/S10DC-281) | 修复成功销毁记录未进入生命周期统计 | 界面设计 | IN_PROGRESS |
| [T05](T05-PG-036.md) | PG-036 | [S10DC-282](https://jira.yuzhicloud.com/browse/S10DC-282) | 验收在用、归档及销毁数据量统计的完整性 | 现有界面走查 | IN_PROGRESS |
| [T06](T06-PG-037.md) | PG-037 | [S10DC-283](https://jira.yuzhicloud.com/browse/S10DC-283) | 验收临时销毁、一键还原与永久销毁 | 现有界面走查 | IN_PROGRESS |
| [T07](T07-PG-038.md) | PG-038 | [S10DC-284](https://jira.yuzhicloud.com/browse/S10DC-284) | 验收目录、表、行列和八类操作的权限覆盖 | 现有界面走查 | IN_PROGRESS |
| [T08](T08-PG-124.md) | PG-124 | [S10DC-370](https://jira.yuzhicloud.com/browse/S10DC-370) | 验收资产目录自动生成、维护与查询 | 现有界面走查 | IN_PROGRESS |
| [T09](T09-PG-125.md) | PG-125 | [S10DC-371](https://jira.yuzhicloud.com/browse/S10DC-371) | 验收标签及标签目录、预置自定义标签、资源打标 | 现有界面走查 | IN_PROGRESS |

## 完成标准

本Story的界面、入口、字段、权限反馈及下一步操作经过共同评审；本期没有后台实现。静态点击成功不等于原Jira已经完成，也不自动代表Feature整体完成。
