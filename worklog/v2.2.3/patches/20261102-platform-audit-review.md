# dts-platform 审计第一轮横向审查

审查日期：2026-11-02。远程开发目录 `/opt/prod/s10/v2.2.3`，分支 `v2.2.3`；源码基线 `312655be2`。范围为平台业务链路的漏记、结果、动作分类、目标、主体、去重和投递。只做 review，未改生产代码、未部署、未执行业务保存或删除。

从门户菜单、平台静态路由和动态路由定位页面，再扫描平台 179 个包含 HTTP 映射的控制器，共 1,034 个映射注解。自动清单用于发现候选，不把“控制器没有直接 audit 引用”当作漏记证明，审计可能位于服务层、过滤器或下游服务。菜单中的 BI/大屏及数据接入还涉及 analytics/ingestion，不能把它们全部算作平台本地实现。

## 现场快照

- 平台审计 2,148 条，其中 669 条 `platform.unclassified`（约 31.1%）。这是存量快照，并非每条都由当前版本产生。
- 分类缺失表中平台有 79 组、累计 718 次命中；命中可能对应已清理日志或合并条目，不能直接与现存日志条数相减。
- 仍有当日新命中：数据源选择、任务列表/观测、工作台模型摘要、物化预览等，说明不全是历史遗留。
- 平台 outbox：384 条 SENT、12 条 DEAD，未见 PENDING/RETRY。DEAD 的错误分类均为 `AUDIT_DELIVERY_PERMANENT`，主要涉及建模身份校验、模型导出、导入预览、创建上下文等；actor 字段为目录 UUID。需要关联接收端拒绝证据，不能直接推断这些都是机器账号、伪造用户或已经丢失的人名。
- 本轮运行平台镜像声明 revision `4750fb5a`，管理端声明 `948f65a2`。与上一轮相比管理端镜像已更新，不再沿用旧镜像状态判断。已核对平台 AuditService、AuditLoggingFilter 在运行镜像声明提交与审查源码之间没有源码差异；未解包运行 JAR 做二进制证明。

## 缺陷与风险

| 编号 | 优先级/证据 | 发现与影响 | 定位 |
| --- | --- | --- | --- |
| P01 | P1，实际类隔离复现 | 未处理 RuntimeException 逃出请求链、响应尚未设置为 500 时，filter 已捕获 failure，却仍仅按 HTTP 状态和响应体判定结果，记录 SUCCESS。异常错误分发发生在其后，不能依赖最终客户端 500 自动纠正审计 | AuditLoggingFilter.java:119–140、188–197、317–321 |
| P02 | P1，实际类隔离复现 | 两秒读去重没有筛选条件、分页、metadata/payload、result，且在持久化前占用指纹。不同查询被合并；重复失败查询被合并；首次 enqueue 抛错后立即重试被跳过。这三个场景均只调用一次 enqueue | AuditForwarderService.java:191、342–355 |
| P03 | P1，源码路径确认 | GET `/api/modeling/**` 被整体当作 supplementary 排除，包含模型列表、详情、版本等真正业务查看。ModelSpecResource 的 list/get/revision 调用应用服务，服务 get/list 没有对应查询审计；不能靠创建/更新的成功审计替代查看留痕。失败的建模 GET 同样可能被排除；身份过滤器的独立拒绝记录需要单列核查 | AuditLoggingFilter.java:262–274、339–365；ModelSpecResource.java:148–177；ModelSpecApplicationService.java:1530–1552 |
| P04 | P2，数据库和源码确认 | 大量兜底动作仍是“查看DATA-SOURCE-SELECTIONS”“查看任务”等路径推导名称，缺少稳定 code 或目录登记；合法动作也存在历史漏登记，如 MODELING_COLUMN_SYNC、INGESTION_MAPPING_SYNC。必须逐动作核对当前生产端、公共目录与管理端迁移，不能全局把 unknown 改成某个模块 | 分类缺失证据表；AuditLoggingFilter.buildEvent / applySemanticHints；管理端 AuditV2Service 的 NO_CATALOG_MATCH 分支 |
| P05 | P2，数据库和源码确认 | 路径关键字被误当业务动作：GET `/api/sql/saved-queries` 被记作“保存saved-queries”且 UPDATE（ID 15737 等）；GET `/api/etl/dbt/sync/status` 被记作“同步DBT模型”；POST `/api/modeling/model-specs/workbench-summaries` 是摘要读取，却被记为“新增model-specs”且 OTHER（ID 15981 等）。只按 HTTP 方法也不足以判定动作 | AuditLoggingFilter.applyPriorityOperationHint；SqlWorkbenchResource.java:181–190；现场证据 |
| P06 | P2，源码确认 | SQL 保存查询的新增/更新/删除审计，把 principal.getName() 作为 resourceId，而非真正保存查询 ID；更新/删除方法已有 id，却没有用于审计目标。无法从记录准确定位修改了哪条保存查询 | web/rest/sql/SqlWorkbenchResource.java:163–196 |
| P07 | P1 可靠性风险，源码确认，未做服务级故障注入 | AuditService 在获得有效入队回执之前 markDomainAuditSafe；provider 缺失或后续入队失败时，filter 已认为领域审计完成，不能补记；filter 兜底本身失败最终仅 WARN。outbox 保障的是“已成功入队”的记录，不能覆盖入队前丢失 | AuditService.java:584–595；AuditLoggingFilter.java:138–157、224–225 |
| P08 | P2，源码确认 | HTTP 兜底 resolvePrimaryAuthority 使用 findFirst，只保留一个 authority。管理端已兼容单数 actorRole，但平台仍无法完整保留一个用户的全部角色，且集合首项不一定代表实际业务角色 | AuditLoggingFilter.java:1254–1264；AuditForwarderService.toRequestBody |
| O01 | 现场待处置事项 | 12 条 DEAD 是明确的待处置记录；当前通用错误码不足以说明是哪一个接收校验失败。先定位 actor UUID 与接收身份约定、拒绝原因及事件幂等回执，再按受控重放流程处理。本轮没有重放或修改 DEAD 记录 | PlatformAuditOutboxRepository / AuditOutboxDispatcher；outbox 只读快照 |

### 隔离复现结果

在远程开发目录下的 git-ignored `builds/dist/platform-audit-review-20261102` 中编译临时 harness，加载实际平台编译类，使用模拟 repository/forwarder 注入故障；不接触业务数据库，不修改 repo 生产/测试源码。

```text
DIFFERENT_QUERY enqueue_calls=1
REPEATED_FAILURE enqueue_calls=1
AFTER_STORAGE_FAILURE enqueue_calls=1
UNHANDLED_EXCEPTION audit_result=SUCCESS
```

前三个场景各执行两次 record；预期分别保留两个不同查询、两次失败尝试、以及首次存储失败后的再次入队尝试。第四个场景抛出的 RuntimeException 保留，但审计结果错误地为 SUCCESS。harness 使用本机 Maven 缓存中的依赖集合，存在多日志绑定警告；核心断言实际执行成功。这不是整套服务集成测试、正式构建或页面验收。

## 页面到审计能力矩阵

| 页面/业务面 | API/链路代表 | 已有能力 | 当前缺口或下一验收点 |
| --- | --- | --- | --- |
| 工作台、待办、领导概览 | /api/workbench | 领域动作、前端事件入口、限流和参数清洗 | 前端事件仅能证明用户客户端上报，不能替代保存/审批等服务端结果；逐项核对过滤条件去重 |
| 数仓规划、数据域、过程、分层、集市 | /api/modeling/plans 等 | 部分领域动作、写入兜底 | 读取排除规则过宽，物化预览仍有分类缺失 |
| 模型工作台、逆向建模、维度 | /api/modeling/model-specs、imports、dimension-definitions | 模型新增/修改/删除已有部分服务审计，部分关键动作使用 strict outbox | 查看/版本/依赖、批量摘要、导入失败和身份拒绝完整性，按按钮追踪 |
| 数据接入、连接器、默认策略 | /api/ingestion/*、/api/infra/* | 平台代理与 ingestion 自身日志 | 当前多项 NO_CATALOG_MATCH；需要区分同一动作的跨服务辅助事件与真正重复记录 |
| 数据标准、指标、关系图 | /api/modeling/standards、/api/governance/* | 部分明确动作和质量 recorder | standards 读取同样受建模 GET 排除规则影响；需查导入/导出及拒绝分支 |
| SQL Studio、即席查询、脚本 | /api/sql、/api/sql/v2、/api/development/scripts | SQL IDE 有专用动作目录，多项显式审计 | 保存查询读取误记保存，CRUD 对象错误，脚本读取存在目录缺失 |
| 资产、血缘、权限、质量 | /api/catalog、/api/governance | catalog/quality/permission 多处领域审计 | 现场 GET 被记作 UPDATE；逐项核对 catalog 类型配置，区分历史数据与当前产生 |
| 运维、实例、告警、补数 | /api/ops 等、outbox replay | 实例查询已有明确模块，投递有重试/死信和保留策略 | 故障告警、死信拒绝细因、入队前失败，以及后台空任务的审计语义 |
| 数据服务、BI、数据门户/大屏 | /api/services、analytics 代理 | 服务 API 列表/详情有明确动作，analytics 独立 producer | 跨 producer 目录、权限和事件关联需单独验收，不能仅凭平台过滤器推断 analytics 全覆盖 |

## 已有保护与限制

- 平台已经有持久 outbox、payload hash、租户归属、eventId 幂等、重试、死信、受控重放和已投递保留清理。本轮不将“没有可靠审计”一概套在整条链路上；重点是入队前与语义层缺口。
- 当前平台过滤器已不接受客户端 X-Audit-Silent/auditSilent 来关闭写兜底。不能把管理端曾经的静默漏洞未经复现地再次列为平台现存缺陷。
- 三员登录凭据只用于内存中认证，未写进证据。现场平台登录 API 返回 200，随后 6 个只读业务 GET 均返回 401；本轮没有绕过会话/身份检查。正向逐按钮和三员可见范围验收仍待有效业务会话补齐，401 或缺少查询日志不能作为该业务接口漏记的实测证明。
- 前端只完成菜单、路由、组件与接口的静态对应，没有宣称点击了所有页面。当前工作区有其他会话未提交的模型构建改动，本报告不审查或改动那些未完成实现。
- 后台系统任务的空运行语义承接前轮 R13，仍需单独复核。本轮不根据缺失字段把近期 scheduler 事件一律认定为“处理 0 项”。

## 修复顺序与验收原则

1. 先修 P01/P02/P03/P07：异常不能成功、不同查询与失败不能误去重、入队失败必须可追踪、关键业务读取不能整段跳过。
2. 按页面按钮确定动作、稳定 code、正确对象及结果，同时登记管理端目录；覆盖查询、预览、测试、导入、导出、授权、发布、执行、取消等，而非只补 CRUD。
3. 审计保留 actor 原始身份并分清用户/系统任务，保留完整角色；不以资源名替代人名，不把未知身份直接伪装成某个人。
4. 历史记录不批量覆盖、不清空；旧未知动作的修正方案需要保留来源与原值。死信按已有受控机制处理，不直接改 SENT。
5. 每个缺陷补成功、业务拒绝、权限拒绝、参数错误、异常/存储故障及重复请求的相应验证。按源码/测试、正式交付包、容器部署、真实页面分别报告。

本报告完成的是第一轮横向审查与共性缺陷确认，不是 1,034 个接口或全部按钮的最终验收结论。

证据目录：`20261102-platform-audit-review/`，含控制器候选清单、数据库只读快照、真实 API 状态和隔离复现输出。临时 harness 和 classpath 文件留在 git-ignored builds/dist，未纳入生产源码。无部署、业务数据修改或死信重放。
