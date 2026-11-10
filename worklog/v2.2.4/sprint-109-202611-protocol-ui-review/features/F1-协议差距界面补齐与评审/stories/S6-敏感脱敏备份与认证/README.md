# S6：敏感脱敏备份与认证

归属：[F1协议差距界面补齐与评审](../../README.md)。状态：IN_PROGRESS；负责人：待确认。  
场景：安全管理人员配置识别、脱敏、备份及认证交互。

## 范围和观察结果

按业务入口查看本Story的静态页面，走通主要控件和反馈；所有数据均为示例，无真实后台交互。

正常、空数据、加载、禁用、错误、权限与成功状态由评审工具条切换。字段和审批口径不明时，在共同评审记录中保留待决问题。

## Task

| Task | 原事项 | Jira | 内容 | 本期性质 | 状态 |
|---|---|---|---|---|---|
| [T01](T01-PG-039.md) | PG-039 | [S10DC-285](https://jira.yuzhicloud.com/browse/S10DC-285) | 支持敏感数据识别规则维护和数据值扫描 | 界面设计 | IN_PROGRESS |
| [T02](T02-PG-040.md) | PG-040 | [S10DC-286](https://jira.yuzhicloud.com/browse/S10DC-286) | 支持批量脱敏任务定义、执行及结果查询 | 界面设计 | IN_PROGRESS |
| [T03](T03-PG-041.md) | PG-041 | [S10DC-287](https://jira.yuzhicloud.com/browse/S10DC-287) | 实现备份计划与定时执行的联动 | 界面设计 | IN_PROGRESS |
| [T04](T04-PG-042.md) | PG-042 | [S10DC-288](https://jira.yuzhicloud.com/browse/S10DC-288) | 补齐增量备份及恢复验证 | 界面设计 | IN_PROGRESS |
| [T05](T05-PG-043.md) | PG-043 | [S10DC-289](https://jira.yuzhicloud.com/browse/S10DC-289) | 验收应用系统与数据库的备份恢复范围 | 现有界面走查 | IN_PROGRESS |
| [T06](T06-PG-061.md) | PG-061 | [S10DC-307](https://jira.yuzhicloud.com/browse/S10DC-307) | 配置并验证运行账号的密码策略 | 界面设计 | IN_PROGRESS |
| [T07](T07-PG-062.md) | PG-062 | [S10DC-308](https://jira.yuzhicloud.com/browse/S10DC-308) | 配置并验证登录失败保护 | 界面设计 | IN_PROGRESS |
| [T08](T08-PG-066.md) | PG-066 | [S10DC-312](https://jira.yuzhicloud.com/browse/S10DC-312) | 完成甲方 PKI/CA 和 USBKey 真机登录验收 | 现有界面走查 | IN_PROGRESS |

## 完成标准

本Story的界面、入口、字段、权限反馈及下一步操作经过共同评审；本期没有后台实现。静态点击成功不等于原Jira已经完成，也不自动代表Feature整体完成。
