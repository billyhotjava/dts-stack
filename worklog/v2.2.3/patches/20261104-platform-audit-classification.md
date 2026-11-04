# dts-platform 未分类审计日志补齐（第二轮）

2026-11-04，远程 `/opt/prod/s10/v2.2.3`，分支 `v2.2.3`，源码基线 `4857e22df432fa402c135ffb8ad9fd8b27cc30d8`。承接 [上一轮修复](20261103-platform-audit-fix.md)，聚焦截图中 2026-11-04 13:03 左右的新日志和现存未分类路径，不修改业务实现或历史日志。

## 现场定位

只读快照时间 2026-11-04 13:05:43 +08：审计记录 8,545 条，platform 7,952 条，其中未分类 2,913 条。数字包含旧记录，不能当作当前版本新产生的缺陷数。当日新未分类记录归一化后涉及 19 类路径；存量未分类记录共 95 类方法/路径组合（其中一类是没有 request URI 的领域动作）。

现场平台镜像 ID `sha256:a80e594894c17d9665e7f52209f1235eeb8b6611997c54495e1fd3a7c0ef7b66`、revision `4857e22df432fa402c135ffb8ad9fd8b27cc30d8`；管理端镜像 ID `sha256:641bc31147eb6633354e2186fb3c388a4112ce69db7d86ada3da1d2b0513f7ea`、revision `ff856c0f176c95d16ba2e9c8266caebbfdde7423`。上一轮 35 条映射及迁移已生效，新产生的模型列表与摘要记录可以正确分类。本次发现的是剩余路径缺口，不能再解释为上一轮未部署。

截图对应的真实请求：

| 原动作/问题 | 真实接口 | 修复后的含义 |
| --- | --- | --- |
| 发布plans | POST /api/modeling/plans/{planId}/release-candidates/progress | 查询模型构建发布进度，QUERY |
| 发布plans | POST /api/modeling/plans/{planId}/release-candidates/checks | 检查模型构建条件，EXECUTE |
| 查看model-specs | GET /api/modeling/model-specs/{id}/build-status、lifecycle、definition-inputs、authoring-context | 分别记录构建状态、生命周期、定义来源、编辑上下文 |
| 新增model-specs | POST /api/modeling/model-specs/upstream-availability、upstream-fields | 查询上游可用性、上游字段，QUERY |
| 未分类的规划来源/接入版本等 | warehouse-plans/{id}/baseline/sources、ingestion/tasks/{id}/revisions 等 | 使用对应中文动作、模块和真实目标 |
| 已分类但动作仍错 | GET model-specs/workbench、access-capabilities 被宽泛的 {id} 匹配 | 明确登记静态路径，模型详情的 ID 限制为 UUID，保留列表查询无对象 ID 的语义 |

## 修改范围

- 在现有 PlatformHttpAuditCatalog 中新增 **83 条精确方法/路径规则**，总计 118 条。逐条对照控制器，覆盖模型工作台、构建与发布进度、规划、导入任务、执行绑定、接入执行/版本、SQL 结果和标签等现存缺口；详情使用模型、候选版本、任务或运行的实际 ID，列表/批量查询不拿路径文字充当对象 ID。
- 新增管理端迁移 `20261104_01_platform_http_audit_catalog.xml` 并注册到 master：83 个 HTTP 动作和 1 个已在业务代码使用但未登记的 `MODELING_DIMENSION_DEFINITION_RESTORE`，共 **84 个动作**。恢复业务维度动作同时加入公共目录并同步 admin/platform 两份 fallback。
- 短窗口去重不再合并 HTTP POST 查询。此前指纹未包含请求体，新增 QUERY 分类后，等长但不同条件的 POST 查询可能被合并；现在保留这些请求的每次证据，不引入新的请求体存储或去重机制。GET 的既有成功读取去重保持原语义。
- 不新增 catch、重试或异常框架。没有将所有 modeling 路径一律映射为某个模块；未知动作继续保留分类缺失证据。

95 类存量组合中，92 类能对应本轮完成后的 HTTP 目录；其余三类分别是已有独立语义规则的内部治理策略、此轮补登记的恢复维度领域动作，以及已从当前控制器移除的历史 `/api/modeling/sql-models/batch-import`。不为已移除接口新造规则。历史日志不批量覆盖、重写或清空；本轮保障后续新产生的动作能正确分类。

新增目录使用 ON CONFLICT DO NOTHING，保留现场人工分类。回退应用时保留新增字典，兼容延迟投递的 outbox；不删除审计记录或修改 DEAD 状态。

## 影响分析与测试

修改前更新落后 20 个提交的 GitNexus 索引，使用磁盘存储和 2 个解析 worker，最终索引 182,228 nodes、454,860 edges、1,019 flows。索引仍存在流程预算截断、接收者类型推断缺口，不能把 0 个已关联流程解释为没有运行影响。

- PlatformHttpAuditCatalog.apply：upstream LOW，直接调用方 AuditLoggingFilter.buildEvent，进一步影响 doFilterInternal，共 2 个已解析符号。
- AuditForwarderService.isSuccessfulRead：upstream LOW，直接调用方 persist、shouldSkipByDedupe，涉及 8 个已解析审计符号。
- 目录类和回归类入口为 UNKNOWN，结合源码与 JUnit 调用核对。新测试类尚未入索引时不把“找不到”当作零风险。
- 提交前 detect-changes：12 个源码/配置/测试文件、9 个符号，汇总 LOW；实际目录匹配方法、queryFingerprint 等方法体未扩大改动。

按用户要求，完成全部生产代码、迁移、测试类和合约数据后才执行测试。首轮唯一失败为新测试将 AuditOperationKind.UPDATE 与字符串 UPDATE 比较；实际 83 个动作的接收分类循环已经执行通过。修正枚举断言后统一重跑，Maven exit 0：**270 项全部通过，0 failures / errors / skipped**。

| 模块 | 测试数 |
| --- | ---: |
| dts-common | 14 |
| dts-platform | 168 |
| dts-admin | 88 |

新增生产端测试对 83 条路径分别检查 200、403、409、500：稳定动作码、中文动作、类型、模块、对象和结果均正确；成功目录用户查找保留既有辅助读取排除，失败仍留痕。另测未知静态路径不再当作模型 ID、等长不同请求体的 POST 查询保留两次记录。管理端使用真实 PostgreSQL 执行迁移两次，通过真实目录查询、AuditV2Service 和 AuditRecorder 写入分类结果，并验证人工分类不被覆盖。

静态检查：git diff --check、XML 解析、83 个新 HTTP 动作登记及公共/fallback 目录逐字节一致性通过。测试是指定审计相关集合，不代表全仓库全量测试或覆盖率承诺。

远程正式 Maven 模块测试命令的参数为 `-B -q -o -pl dts-platform,dts-admin -am -Dtest=PlatformAudit*Test,Audit*Test,SqlWorkbench*Test,ModelingPermissionAudit*Test,ModelingIdentityFilter*Test,GovernancePolicyAuditClassificationTest -Ddts.test.postgres.unrestricted=true -Dsurefire.failIfNoSpecifiedTests=false test`，运行于既有 ARM 工具镜像 `maven:3.9.9-eclipse-temurin-21`，未从开发目录启动另一套 DTS 服务。完整日志位于 git-ignored `builds/dist/platform-audit-coverage-20261104/tests-final.log`。

## 交付与真实页面状态

| 阶段 | 本轮结果 |
| --- | --- |
| 源码与测试 | 已完成；270 项通过。 |
| 正式构建/交付包 | 尚未完成。固定构建目录仍有另一会话 6 份未跟踪的建模操作手册/测试报告/试用报告（各 md、docx），不属于本轮审计修复，需先完成提交才能满足 AGENTS.md 的干净工作区要求。未隐藏、移动、回滚或夹入本次提交。正式标签继续以 imgversion.conf 的 dts-admin:1.0.0、dts-platform:1.0.0 为准。 |
| 容器部署 | 未执行本轮发布；未修改 /data/dts-stack、运行容器或历史 DEAD。待正式包可核对后取得用户确认再部署。 |
| 外部 Chrome | 已通过 CDP 连接外部 Chrome/156，用用户提供的 xiezm 正常登录业务端，落在 /#/workbench，登录和会话 API 返回 200。auditadmin 已经通过外部 Chrome 正常登录管理端 /admin/audit，实际看到审计表格和未分类记录。模型工作台导航遇到跳转及网络加载超时，尚未完成逐按钮验收；本轮代码尚未部署，不能将现网页面当作修复生效证明。 |

发布后的验收重点：由业务账号进入模型列表与详情，查看构建状态/发布进度、上游来源、导入任务、规划来源及接入任务版本，再由 auditadmin 核对新记录的中文动作、模块、目标与结果；确认进度查询不再显示“发布plans”。旧未分类记录仍保留原始证据，不应据此判断新版本失效。

证据目录：[20261104-platform-audit-classification](20261104-platform-audit-classification/)，保存归一化存量路径、控制器对应清单、83 条规则、测试摘要、源码哈希、影响分析和不含凭据的浏览器结果。

补充核查：13:05:43 后至提交前新产生的 21 组未分类方法/路径，全部能匹配本轮完成后的精确目录。这是源码映射核对，仍需部署后验证接收结果。
