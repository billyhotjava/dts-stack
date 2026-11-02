# F3：同一大屏按部门显示数据

产品能力：DTS-SCREEN-DEPARTMENT-DATA-SCOPE；版本：v2.2.3；规划日期：2026-10-24；修订：2026-10-26。
状态：**DRAFT**；优先级：P1（越权防护为 P0）；负责人、时间盒和容量待指派。
基线：草稿锚定 `97c295a402b978219f594efc8cfa0739f2caa412`；2026-10-26 修订按本地同步副本核对，引用的源码文件在 `068792092` 上未变。

需求：用户提出“不同部门的人，怎么能在同一张大屏上看不同部门的数据”。2026-10-26 按 [F3 草稿复核](../../it/20261025-f3-draft-review.md)（FR01–FR09）和此后的用户决定修订：首批范围收窄，部门键统一由 F4 完成，数据范围按角色确定。

## 1. 目标与首批范围

大家共用同一块大屏和同一个地址，各自登录后，指标、图表和明细只显示自己有权看的数据。大屏访问权、业务数据范围、密级是三个独立条件，同时满足才返回数据。

**首批只做现场的“项目执行”屏**（7 号屏，38 个组件、13 个查询）和与它同源的项目驾驶舱接口：

- 13 个查询改为服务端持有的数据集，浏览器只提交数据集引用和合法筛选，不再提交 SQL；
- 驾驶舱接口（`/bi/api/project-cockpit/*` 及其公开链接版本）按同一份部门范围过滤；
- 受限账号（范围为 `DEPTS` 或 `NONE`）只能执行**已发布大屏里保存的查询**：浏览器只提交大屏、组件和参数，服务端按已发布版本取出 SQL 或查询定义再执行，并检查此人有该大屏的读权限。浏览器自己提交的 SQL、MBQL、旧 Card、导出、预热对受限账号一律拒绝，以后逐项开放（D-F3-08，T03）；
- 其他已发布大屏照常可用，首批不按部门过滤，部门员工看到的数据与现在相同（仍受大屏权限和密级控制）；T01 请业务确认可以接受；
- 责任部门按“任务的责任部门”计算，T01 请业务确认；不扩大为“参与项目的所有数据”。

不按登录人建库、复制模型或生成 DAG；模型仍由 dbt 加工，Airflow 负责公共调度。

后续候选（不在本期）：部门树继承、跨部门授权（含给本地部门指定可看的 MDM 部门）、其他大屏的逐个转换。

## 2. 决策与规则

| ID | 决策 | 状态 |
|---|---|---|
| D-F3-01 | 部门数据范围以 dts-admin 主数据为准（组织、人员所在部门、角色）；platform、analytics、dbt 只使用，不另建一份 | 用户已定（2026-10-25） |
| D-F3-02 | 各服务统一用 `deptCode` 表示部门，由 F4 完成 | 用户已定（2026-10-25） |
| D-F3-03 | 数据范围按角色确定，见下表 | 用户同意（2026-10-26，随精简方案） |
| D-F3-04 | 本地部门（`DTS-` 编码）的人员：业务数据里没有这个部门时，大屏显示“本部门暂无数据”；业务系统确有该部门时，T04 的部门名称对照可以指向本地编码 | 用户同意（2026-10-26，方案 A+B，随精简方案） |
| D-F3-05 | 人员的部门、角色或密级变化后撤销其 platform 和 analytics 会话，下一次请求重新登录。通知失败时，范围接口核对 admin 库中此人的当前资料，最多 1 分钟后拒绝旧身份继续取数（T02）；沿用现有内部接口，不新增消息系统 | 用户同意（2026-10-26，随精简方案）；复核补齐角色撤销与通知失败处理，核对改读 admin 库并允许 1 分钟延迟 |
| D-F3-06 | F3 编码在 F4/T04 之后开始；现场启用以 F4 升级写 `DEPT_CODE_UNIFIED=COMPLETE` 为前提；F4 回滚时 F3 的受限大屏同时停用 | 自检结论（2026-10-26） |
| D-F3-07 | 不修改 PKI 登录（同 F4/D45）；生产环境只用证书登录 | 用户已定（2026-10-26） |
| D-F3-08 | 受限账号只执行已发布大屏里保存的查询，不接受浏览器提交的 SQL。不靠解析 SQL 判断是否用到受保护的表，也不按数据库连接整体拒绝：现有大屏都绑同一个查询数据库（`it/` 中 324 处查询都写 `{{DATABASE_ID}}`），整体拒绝会让部门员工打不开其他大屏 | 用户同意（2026-10-26，复核建议） |

数据范围（D-F3-03）：

| 账号 | 能看的业务数据 |
|---|---|
| 研究所领导（`ROLE_INST_LEADER`）、研究所数据管理员（`ROLE_INST_DATA_OWNER`） | 全所，含本地部门 |
| 部门领导、员工 | 本部门 |
| 没有部门的账号（三员、服务账号等） | 不返回业务数据 |

这与平台现有的资产权限一致：研究所领导可读全部资产、研究所数据管理员可管理全部资产（E14）。范围只按上表的角色确定，不按职务名称推断。

| ID | 要求 | 可观察结果 |
|---|---|---|
| R24 | 同一大屏按登录人的范围展示 | A、B 打开同一 screenId 和地址，各自只看到自己范围内的数据 |
| R25 | 身份和部门由服务端确认 | 伪造参数、请求头或未知部门不能扩大范围；没有部门或部门无法识别时不返回业务数据 |
| R26 | 数据范围、大屏权限和密级同时检查 | 有大屏权限但来源无权或密级不足仍拒绝 |
| R27 | 先限制记录，再计算指标；首批开放的入口结果一致 | 数量、完成率、下钻、筛选选项都不含其他部门；多重授权不重复计数 |
| R28 | 缓存和权限变化遵守当前范围 | 部门或权限变化后，下一次请求不再返回旧范围的数据 |
| R29 | 旧屏按清单转换，保留客户内容和原密级 | 只改获准的数据绑定，不整体覆盖 `components_json` |
| R30 | 正式交付、升级和回退仍保持隔离 | 回退不能恢复受限账号的全量查询 |
| R31 | 公开链接按真实观看者授权 | 受限屏的公开链接要求登录，并按观看者本人的范围和大屏权限返回数据 |

已知风险（不在 F3 处理）：只差大小写的两个 MDM 人员是两个人，如果证书 CN 区分大小写，第二个人用证书登录会进入第一个人的账号，看到第一个人部门的数据（F4 账本 C92）。F4/T01 统计现场有几对。

## 3. 现状证据与缺口

以下是源码事实，不是运行验收：

| 证据 | 现状与缺口 | 位置 |
|---|---|---|
| E01 | forward-auth 只覆盖 `X-DTS-Dept-Code` 等七个头；`PlatformContext` 却优先读不在覆盖列表中的 `X-DTS-Dept`、`X-DTS-Classification`，浏览器可以伪造（FR01，现存 P0，F2 的密级校验同样受影响） | [traefik-dynamic.yml](../../../../../services/dts-proxy/dynamic/traefik-dynamic.yml#L29)、[PlatformContext](../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/web/support/PlatformContext.java#L15) |
| E02 | analytics 识别 `rls:department:字段`，只生成单部门等值条件；没有部门时直接拒绝 | [AnalysisPolicyPlanner](../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/analysis/AnalysisPolicyPlanner.java#L35) |
| E03 | 发布端 `policyRefs` 写入的是密级快照 UUID，全仓没有生成 `rls:department:` 的代码 | [QueryDatasetContractSnapshotAssembler](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/sql/QueryDatasetContractSnapshotAssembler.java#L428) |
| E04 | 旧屏的 SQL 由浏览器提交，经 `/bi/api/dataset` 到 `executePrepared`，只生成旧版 hash，不做部门过滤 | [useCardDataSource](../../../../../source/dts-platform-webapp/src/analytics/pages/screens/hooks/useCardDataSource.ts#L548)、[DatasetResource](../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/web/rest/DatasetResource.java#L126)、[AnalysisQueryGateway](../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/analysis/AnalysisQueryGateway.java#L126) |
| E05 | 统一网关缓存按账号分区，键中含部门和角色 | [AnalysisQueryGateway](../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/analysis/AnalysisQueryGateway.java#L183) |
| E06 | 平台行过滤规则是按角色匹配的自由 SQL 字符串；拒绝时返回 `authorized=true` 加 `"1 = 0"`；analytics 中唯一的使用者是驾驶舱的“有规则即拒绝”（FR04） | [AssetPermissionInternalResource](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/web/rest/internal/AssetPermissionInternalResource.java#L163) |
| E07 | 编译器能在汇总前加参数化条件，但过滤的是 baseSql 的结果；baseSql 已丢失部门或已汇总时无法补救 | [AnalysisSqlCompiler](../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/analysis/AnalysisSqlCompiler.java#L94) |
| E08 | 预热直接调用 `runNative`，写入调用者自己的缓存 | [ScreenWarmupService](../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/ScreenWarmupService.java#L152) |
| E09 | 驾驶舱接口整表读取 `biz_dwd_project_node_v2` 等 PJM 表，再按浏览器传入的 `deptId` 与业务部门名称在内存中比较（FR02） | [ProjectCockpitResource](../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/web/rest/ProjectCockpitResource.java#L185)、[ProjectCockpitService](../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/ProjectCockpitService.java#L1490) |
| E10 | 公开链接接口已要求登录；屏数据接口检查大屏读权限，驾驶舱公开接口没有检查（FR08） | [PublicResource](../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/web/rest/PublicResource.java#L216)、[L229](../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/web/rest/PublicResource.java#L229) |
| E11 | 驾驶舱服务是单例，节点数据存在共享字段中，每次请求重写；改成按人加载时会互相覆盖（FR03） | [ProjectCockpitService](../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/ProjectCockpitService.java#L46)、[L488](../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/ProjectCockpitService.java#L488) |
| E12 | platform 会话在登录时固定部门和人员密级，续期时不更新；会话 30 分钟滑动续期，人一直在用，旧部门就一直有效 | [PortalOpaqueTokenIntrospector](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/security/session/PortalOpaqueTokenIntrospector.java#L51)、[PortalSessionRegistry](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/security/session/PortalSessionRegistry.java#L100) |
| E13 | 部门键是编码和节点 ID 混用，由 F4 统一（FR06） | [F4](../F4-全平台统一部门编码/README.md) |
| E14 | 平台资产权限中，研究所领导可读全部资产，研究所数据管理员可管理全部资产；工作台对研究所领导的说明是“所内大屏 / 全所” | [AssetPermissionService](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/permission/AssetPermissionService.java#L118)、[KpiRow](../../../../../source/dts-platform-webapp/src/pages/workbench/components/KpiRow.tsx#L13) |
| E15 | 大屏的 SQL 取自大屏配置，参数（`parameters`）与 SQL 分开提交；`it/` 中 pjm、eqp、finance、demo 的大屏都绑同一个查询数据库占位 `{{DATABASE_ID}}`，导入时绑定现场数据库（D-F3-08） | [useCardDataSource](../../../../../source/dts-platform-webapp/src/analytics/pages/screens/hooks/useCardDataSource.ts#L548)、[it/README](../../../s10/_tools/datagovernance/reports/legacy/README-before-reorganization.md) |

PJM 包含 `dept`、`collab_dept`、`supervisor_dept` 等业务部门名称，部分 DWS 保留“项目 × 部门 × 月”粒度；还没有证明所有模型都能得到部门编码。模型的归属部门（信息部）不能当作业务记录的部门。模型包和已有构建问题见 [前端与导入验收记录](../../it/20261024-project-frontend-and-pjm-import.md)。

## 4. 架构方案

职责（D-F3-01）：

| 层 | 职责 |
|---|---|
| dts-admin | 组织、人员所在部门、角色的唯一来源（F4 保证全是编码） |
| dts-platform | 读取 dts-admin 的数据，算出某人对某个数据来源的有效范围，通过内部接口提供 |
| dts-analytics | 执行：数据集查询、驾驶舱接口都按这份范围过滤，并负责缓存与审计 |
| dbt | 使用 dts-admin 的组织树；只维护一张“PJM 部门名称 → `deptCode`”对照表，不另建组织字典 |

查询流程：登录身份 → 大屏权限 → 向 platform 取有效范围 → 与用户筛选取交集 → 参数化编译 → 按范围查缓存或执行 → 返回结果和“当前范围”的显示名称。任何一步无法确认时拒绝，不返回全量。

**范围接口**：扩展现有的平台内部接口 `/api/internal/asset-permission/policy`，返回结构化结果，不再返回 SQL 字符串，也不用 `rls:` 字符串：

| 字段 | 含义 |
|---|---|
| `decision` | `ALLOW` / `DENY` |
| `scope` | `ALL`（全所）/ `DEPTS`（部门编码列表）/ `NONE` |
| `deptCodes` | `scope=DEPTS` 时的编码列表 |
| `securityField` | 数据集上声明的部门字段 |
| `policyVersion` | 按核对过的当前部门、角色和组织目录版本计算，进入缓存键；不能只用会话中登录时记下的字段计算 |
| `reason` | 拒绝原因 |

只有平台能调用这个接口，浏览器不能指定别人的账号来查范围。`policyRefs` 只保留密级快照，不再承担部门规则。

关键要求：

1. 部门字段由服务端在数据集上声明并校验实际存在，客户端不能指定。
2. 范围条件与用户筛选用 AND 组合；`NONE` 时直接拒绝，不省略条件。
3. 多来源 JOIN/UNION 时，每个受保护的来源都要受限；无法证明时拒绝。不用字符串追加 WHERE 改写任意 SQL。
4. dbt 保留明细的责任部门和项目编号；汇总保留部门、项目、时间粒度；完成率保留分子和分母，过滤后重算，不平均百分比。
5. 缓存键包含有效范围和 `policyVersion`；命中前先确认当前权限；不同范围不共用结果。
6. 驾驶舱按请求加载的数据只能存在单次请求内，不能写回单例字段（E11）。
7. 部门、角色或密级变更提交后，dts-admin 通知 platform 和 analytics 撤销此人的会话（D-F3-05）；通知失败记录审计，可按用户名重复撤销，不当作已生效。此外，范围接口在受控查询时核对此人的当前资料：由 admin 内部接口读 admin 库中的人员快照 `admin_keycloak_user`（部门、角色、密级、是否启用），不调用 Keycloak；与会话中登录时记下的值不一致时返回 `DENY / AUTH_CONTEXT_STALE`，要求重新登录。核对结果按用户名缓存最多 1 分钟，所以通知失败时，人员变化最多 1 分钟后生效；admin 不可用且缓存已过期时返回 `DENY / AUTH_CONTEXT_UNAVAILABLE`，也不读旧的结果缓存。组织目录缓存最多 5 分钟：停用的部门最多 5 分钟后失效（F4/T04）。
8. 不改变 F2 的密级规则；每次返回仍检查当前密级。错误、无数据、无权分别显示，不用模板数字掩盖。

## 5. 页面、兼容、发布与回退

在现有项目执行屏上显示“数据范围：本部门（名称）”或“数据范围：全所”。三种状态分开显示：无数据（如本地部门）显示“本部门暂无数据”；无权显示权限提示；来源不可用显示查询失败。不新增菜单，兼容 Chrome 95。

存量转换先列清单：screenId、componentId、来源、查询版本、安全字段、原密级、原授权和内容 hash。只更新获准的数据绑定；遇到用户编辑冲突时停止该项；可重复执行；回退也比较版本，不覆盖之后的用户修改。

启用顺序：服务端能力先上线并核对版本一致，再启用目标屏；旧客户端仍能调用的接口必须已受控。缺少能力时不启用受限屏，不自动退回不带过滤的旧查询。现场启用以 F4 升级完成为前提（D-F3-06）。

回退：优先回到仍有隔离能力的版本；只能回到不支持隔离的旧版本时，先停止受限屏和受保护来源对受限账号的服务，不能用关闭过滤开关的方式恢复全量。镜像标签取自正式 `imgversion.conf`，记录 Image ID、源码 SHA 和包校验和。部署和数据变更另行取得用户授权。

## 6. 非功能约束

| 项目 | 约束与验证 | Task |
|---|---|---|
| 隔离正确性 | 两个部门同一查询、并发、缓存、参数篡改，均不返回越权的行或汇总值；用固定种子逐项比对 | T03/T06/T08 |
| 变更生效 | 部门或权限变更后的下一次请求不再返回旧数据；在途请求的边界由 T01 写明 | T02/T03/T08 |
| 查询预算 | 沿用统一网关现有的超时、行数和并发上限；一次查询的权限调用次数不随结果行数增长；基线由 T01 记录 | T01/T03/T08 |
| 失败处理 | 权限服务不可用时不返回旧的全量缓存；审计含账号、屏、数据集、范围摘要和 `policyVersion`，不记令牌 | T02/T03/T08 |
| 离线与兼容 | 正式 ARM64 包不联网补装；Chrome 95 真实登录（证书）、刷新、换账号回归 | T05/T07/T08 |

## 7. Task 与顺序

| Task | 产出 | 依赖 | 状态 |
|---|---|---|---|
| [T01](T01-确定业务范围与实施基线.md) | 业务口径确认、13 个查询与驾驶舱入口清单、基线数据 | 无 | READY |
| [T02](T02-统一平台部门授权与查询接口.md) | 范围接口（§4）、角色规则、部门/角色/密级变更失效及通知失败处理 | T01；F4/T04 | DRAFT |
| [T03](T03-查询执行缓存与旁路防护.md) | 数据集与驾驶舱按范围过滤、缓存、其他入口拒绝 | T01、T02 | DRAFT |
| [T04](T04-部门编码映射与数仓粒度适配.md) | PJM 部门名称对照表与模型粒度 | T01；F4/T02 | DRAFT |
| [T05](T05-共用大屏接入与存量绑定转换.md) | 项目执行屏改用服务端数据集、范围显示、存量转换 | T01、T02；联调需 T03、T04 | DRAFT |
| [T06](T06-设计跨部门测试与可重复数据.md) | 测试用例与种子 | 本文档 | READY |
| [T07](T07-正式交付升级与安全回退.md) | 正式包、启用前提、回退 | T02–T05；T08 源码集成 | DRAFT |
| [T08](T08-执行集成浏览器与业务验收.md) | 真实集成、页面与业务验收 | T06；T02–T05；T07 | DRAFT |

统计：8 Task，READY=2（T01、T06），DRAFT=6。估算在 T01 列出 13 个查询的来源与改造量后给出，并分别列出驾驶舱请求数据隔离、已发布大屏改由服务端取查询的改造及其他大屏回归、身份核对的调用量。F4 的精简不折算为 F3 的已确认工期。

顺序：FR01 修复 → F4（T04 完成后 F3 可以编码）→ T01 + T06 → 按收窄后的范围估算 → T02、T04 → T03、T05 → T08 首次真实集成 → T07 正式交付 → T08 正式包验收。现场启用在 F4 升级完成之后。

## 8. 验收与完成标准

用例见 [F3 测试方案](../../it/f3-test-plan.md)，F3-TC01–F3-TC25 全部 **NOT_RUN**。

首条验证使用同一个 screenId 和地址：A 部门 10 条任务、完成 4 条、金额 100，完成率 40%；B 部门 6 条、完成 3 条、金额 90，完成率 50%；研究所领导看到 16 条、完成 7 条、金额 190，完成率 43.75%。测试数据来自独立种子，不写进产品页面。

Feature 完成需要：R24–R31 对应的首批路径全部通过；布局、密级、授权没有意外变化；只认同一正式包上的验证结果；源码与测试、正式包、部署、页面四类结果分别记录。

| Gate | 状态 | 缺口 |
|---|---|---|
| G0 领域与交付基线 | GAP | 两个部门的测试身份、PJM 部门名称对照、业务口径和可运行模型待 T01；FR01 与 F4 是前置 |
| G1 设计与容量 | GAP | 范围接口已定方向，字段细节与估算待 T01/T02 |
| G2 实现与开发验证 | PENDING | 未编码 |
| G3 正式制品与恢复 | PENDING | 未构建 |
| G4 QA/业务验收 | PENDING | 未执行 |

## 9. 评审记录

- [F3 方案评审](../../it/20261024-f3-design-review.md)（2026-10-24）
- [F3 草稿复核](../../it/20261025-f3-draft-review.md)（2026-10-25，FR01–FR09）；本次修订已落实其中第 5 节的修订清单，FR01 与 FR06（F4）作为前置单独处理。
