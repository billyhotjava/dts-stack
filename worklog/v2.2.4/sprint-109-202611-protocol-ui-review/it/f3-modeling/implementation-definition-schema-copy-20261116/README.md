# 目录结构复制脱离运行可用性（2026-11-16）

状态：源码/选择性测试PASS；完整F3及Task未交付。

原字段来源预览的CATALOG_TABLE分支改读目录自身的已授权本地字段元数据，不再先用采集、API落地等运行状态否决复制。保留当前身份、实际资产权限、部门范围、模型当前修订/checksum、字段类型/密级、500字段与expectedVersion。返回canAssociate=false，只复制结构，不授予绑定、读数据、执行或写入资格。

原目录读取和PHYSICAL_ASSET/执行路径保留。新增CatalogSourceReferenceReadPort.readDefinitionSchema及原适配器实现，以同一次字段读取生成结构指纹和字段结果；原readFieldDetails复用字段投影。共用字段序列化保持旧普通/API运行指纹黄金值一致，定义预览加入表身份、结构及完整字段元数据，排除采集/API执行状态。新代码没有捕获或重试；权限拒绝不读取字段，元数据存储异常原样传播，真实缺少字段明确不可用。

## 测试

最终32套、415通过、0失败、0错误、0跳过：405项Platform、10项Common。包含65项真实PostgreSQL回归（定义发布24、历史恢复24、设计历史5、定义输入12），不是把65项都称为本次新增目录数据库测试。新增12项使用真实目录适配器和真实字段预览服务，目录JPA仓库/权限为受控单元fixture；生产目录库未连接。

新增用例覆盖STALE、API落地失败、运行证据变化、字段/密级/字段状态/表名变化、资产/部门拒绝、空元数据、异常传播、未确认密级，以及普通/API旧指纹黄金值。原8项字段预览断言保留，改用专用元数据读取样例，原绑定/上游模式继续回归。

TDD首轮9项：3通过、1失败、5错误，证明旧状态短路和API证据要求会阻止复制；第二轮指纹11项：10通过、1失败，复现字段状态/表名未进入定义指纹。修复后11+8项通过，增加API黄金值与运行/定义版本独立断言后完成415项最终回归。中间回归的通过项不与最终结果相加。

PostgreSQL只使用f3_wait_retirement专用QA库及临时schema；完成后jira51_/qa_restore_前缀schema数量为0。没有改产品数据库或schema迁移。

[测试摘要](test-summary.json)、[最终日志](maven.log)、[源文件hash](source-hashes.json)、[本片契约](../../../features/F3-数据建模完善与模块解耦/assets/definition-schema-copy-contract-20261116.md)。GitNexus具体impact与变更见graph-review.json；全仓索引预算限制继续单列为UNRESOLVED。

原结构复制确认与来源请求消费前端测试另有2套、10项通过，见[消费端日志](frontend-contract.log)；与415项后端数量分开记账。未修改前端源码，无新增页面浏览器验收。

## 后续边界

物理绑定的字段目录与映射保存仍沿旧readFields检查；resolvedVersion混入可用性epoch和API执行证据，完整拆分需独立、固定的字段元数据版本，不跳过版本或读取最新字段冒充解耦。actor私有映射的不可变历史、正式包、容器部署、规模测试、登录完整产品页及共同验收继续未完成。无前端菜单/路由/布局改动，沿用原结构复制动作，未把前一片Chrome95组件证据当成本次真实后台页面验收。Task状态仍19 IN_PROGRESS、38 DRAFT、0 DONE。
