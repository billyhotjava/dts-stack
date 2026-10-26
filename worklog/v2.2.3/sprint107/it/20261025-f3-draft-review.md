# F3 草稿复核（2026-10-25）

对象：[F3 同一大屏按部门显示数据](../features/F3-同一大屏按部门显示数据/README.md)、八项 Task、[F3 测试方案](f3-test-plan.md) 与 [F3 方案评审](20261024-f3-design-review.md)。
基线：本地同步副本 v2.2.3 `cfb56540b`。与 F3 锚定的 `97c295a402b978219f594efc8cfa0739f2caa412` 相比，下文引用的源码文件没有变化。
方式：静态读码，同时核对部署配置（Traefik 动态配置、Compose 标签）和既有 IT 记录。未改代码，未调用接口，未在 84.99 复现。

## 1. 结论

方向正确：共用一块屏，服务端按登录人确定范围并过滤，复用现有权限体系，dbt/Airflow 不按人拆分。

**草稿暂不具备进入 T02–T05 编码的条件**，原因有三：

1. 身份头可被浏览器伪造（FR01）。这是**现存**的 P0 问题，F2 的密级校验同样受影响，应先于 F3 单独修复。
2. 入口清单漏了项目驾驶舱整条取数链（FR02/FR03），它和项目执行屏读的是同一批 PJM 表。
3. 部门规则由哪一层产生、哪一层执行没有定论（FR04）；现有两套半成品都接不上。

此外，用户已确认部门数据范围以 dts-admin 主数据为核心依据（D-F3-01），并以统一的 `deptCode` 作部门键（D-F3-02）。草稿 §4 的职责划分和 T04 的映射归属需要按此修订（FR05）；现状里部门键是编码和节点 ID 混用，需要先修复（FR06）。

## 2. 用户决定

| ID | 决定 | 日期 | 影响 |
|---|---|---|---|
| D-F3-01 | 部门数据范围的核心依据是 dts-admin 主数据入口（组织、人员归属及授权），这是核心数据；platform、analytics、dbt 只消费，不另建一份 | 2026-10-25 | README §4 职责、T01、T02、T04 |
| D-F3-02 | admin、platform、Keycloak 统一用 `deptCode` 管理部门（目标口径；现状尚未统一，见 §4.1） | 2026-10-25 | FR06 前置修复、T01、T02、T04 |

源码中 dts-admin 已有的相关主数据（T01 需确认其中哪些构成“部门数据范围”）：

| 主数据 | 内容 | 位置 |
|---|---|---|
| 组织树 | `deptCode`、`orgCode`、`parentCode`、`name`、`shortName`、`keycloakGroupId` | [OrganizationNode](../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/domain/OrganizationNode.java#L27) |
| 人员归属 | `deptCode`、`deptName`、`deptPath`、生效区间，来自 MDM 同步 | [PersonProfile](../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/domain/PersonProfile.java#L38) |
| 角色授权范围 | `scopeOrgId`（空表示全所范围）、数据集、`read/write/export` | [AdminRoleAssignment](../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/domain/AdminRoleAssignment.java#L35)、[校验](../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/web/rest/AdminApiResource.java#L7679) |
| 对平台的出口 | `/api/admin/platform/orgs`，平台通过 `AdminDirectoryGateway.fetchOrgTree` 读取 | [AdminApiResource](../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/web/rest/AdminApiResource.java#L1271)、[AdminDirectoryGateway](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/admin/gateway/directory/AdminDirectoryGateway.java#L79) |

`scopeOrgId` 目前只在 dts-admin 内部使用，platform 和 analytics 都没有读取。登录链路上的 `dept_code` 来自 Keycloak 用户属性，dts-admin 在 `admin_keycloak_user` 中保存其本地镜像。

## 3. 草稿证据核对

| 证据 | 核对结果 | 说明 |
|---|---|---|
| E01 | 需修正 | 不再是“须核验”：`X-DTS-Dept` 与 `X-DTS-Classification` 可被客户端伪造，见 FR01 |
| E02 | 准确 | `rls:department:` 只生成单部门 EQ 条件 |
| E03 | 准确 | 发布端 `policyRefs` 写入的是密级快照 UUID；全仓没有生成 `rls:department:` 的代码（测试除外） |
| E04 | 准确，需补充 | 现场 7 号屏走 `/bi/api/dataset`；SQL 文本由浏览器提交（`NativeQueryTemplateService.render(sqlTemplate, …)`），服务端无法可靠地往里注入过滤，见 FR07 |
| E05 | 准确 | 网关缓存按 `actor.getId()` 分区（[L191](../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/analysis/AnalysisQueryGateway.java#L191)），旧路径只生成 legacy hash（[L140](../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/analysis/AnalysisQueryGateway.java#L140)） |
| E06 | 准确，需补充 | 平台行过滤规则是按角色匹配的自由 SQL 字符串；analytics 中唯一的消费者是驾驶舱的“有规则即拒绝”，见 FR04 |
| E07 | 未逐行复核 | 结论与 FR07 一致：首批改用服务端持有的数据集 |
| E08 | 准确 | 预热直接调用 `runNative`，写入调用者自己的缓存分区 |
| 缺失 | 新增 | 项目驾驶舱 API 与公开驾驶舱 API，见 FR02/FR03/FR08 |

## 4. 发现

| ID / 级别 | 证据与问题 | 影响 | 建议修订 | 任务 / 用例 |
|---|---|---|---|---|
| FR01 P0（现存） | Traefik `platform-forward-auth` 的 `authResponseHeaders` 只覆盖 `X-DTS-Dept-Code`、`X-DTS-Personnel-Level` 等七个头（[traefik-dynamic.yml](../../../../services/dts-proxy/dynamic/traefik-dynamic.yml#L29)）。Traefik v3.5.2 只替换列表中的头，其余客户端头原样透传。`PlatformContext.from` 却优先读 `X-DTS-Dept`（[L15](../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/web/support/PlatformContext.java#L15)）和 `X-DTS-Classification`（[L32](../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/web/support/PlatformContext.java#L32)），这两个头不在覆盖列表中 | 已登录用户自带 `X-DTS-Classification: CONFIDENTIAL` 即可绕过密级：`ScreenPermissionService`、`ProjectCockpitSourceAccess`、`AnalysisPolicyPlanner`、`PublicLinkService.canAccess` 都读取该值。F3 上线后，`X-DTS-Dept` 还可用来切换部门范围 | 拆为独立修复，先于 F3：`PlatformContext` 只读 forward-auth 会覆盖的头（`X-DTS-Dept-Code`、`X-DTS-Personnel-Level`），或把两个头加入 `authResponseHeaders` 让 Traefik 删除客户端值；补伪造头负向测试。修复前在 84.99 用授权测试账号复现：带伪造头访问一张机密屏，预期 403 | 新 hotfix；F3-TC03 |
| FR02 P0 | `/bi/api/project-cockpit/*`（含带 `dept` 参数的 `drill/{target}`，[ProjectCockpitResource](../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/web/rest/ProjectCockpitResource.java#L185)）和 `/bi/api/public/screen/{uuid}/project-cockpit/*`（[PublicResource](../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/web/rest/PublicResource.java#L229)），在 Java 中整表读取 `biz_dwd_project_node_v2`、`ods_project_subject_domain_v2`，再按浏览器传入的 `deptId` 在内存过滤（[L1490](../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/ProjectCockpitService.java#L1490)）。大屏模板 `projectManagementCommandCenterTemplate.ts` 的跳转也带 `deptId` | 与项目执行屏同源，是受限账号取得全量数据的旁路。是否安全取决于规则放在哪一层：放在平台行过滤时，`ProjectCockpitSourceAccess` 拒绝（`RESTRICTED_SOURCE`，[L90](../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/projectcockpit/ProjectCockpitSourceAccess.java#L90)），不泄露但整个驾驶舱不可用；只放在 analytics `policyRefs` 时，驾驶舱照样返回全量 | 补入 README §3 证据表与 T01 入口清单。T03 的首批二选一：驾驶舱消费同一份部门范围，或对受限账号明确拒绝。`deptId`/`dept` 只能在授权范围内进一步缩小 | T01/T03；F3-TC05/07 |
| FR03 P0（实施约束） | `ProjectCockpitService` 是单例，节点数据存放在共享字段 `volatile nodes`（[L46](../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/ProjectCockpitService.java#L46)），每次请求都在 `refreshFormalData` 中重写（[L497](../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/ProjectCockpitService.java#L497)） | 现在所有人看到的都是全量，所以没有串数。一旦在加载时按用户过滤，并发请求会互相覆盖，造成跨用户泄露 | 驾驶舱改造时，按请求范围加载的数据只能存在单次请求内（局部变量或请求对象），不能写回单例字段；补并发双账号用例 | T03；F3-TC08 |
| FR04 P0 | 规则产生和执行没有接通：平台 `CatalogRowFilterRule` 按角色匹配自由 SQL 字符串（[L170](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/web/rest/internal/AssetPermissionInternalResource.java#L170)），非 v1 接口拒绝时返回 `authorized=true` 加 `"1 = 0"`（[L163](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/web/rest/internal/AssetPermissionInternalResource.java#L163)）；analytics 的 `rls:department:` 没有生产者 | “配置一下即可”不成立；若两套都扩展，会出现两份部门规则真相 | T02 写定：部门范围依据来自 dts-admin（D-F3-01）；平台 `/api/internal/asset-permission/policy` 返回结构化范围（安全字段、允许的部门编码集合、策略版本、允许/拒绝），不返回 SQL 字符串；analytics 网关、驾驶舱、`/dataset` 只消费这一份；放弃 `rls:` 字符串方案；调用方须处理 `"1 = 0"` 这种拒绝形式 | T01/T02/T03；F3-TC02/04/05 |
| FR05 P1 | 草稿 §4 写“dts-platform 维护统一数据授权”，T04 写“dbt 建立部门名称/别名到组织编码的映射” | 与 D-F3-01 不符；dbt 侧会形成第二套组织字典（违反 A4“禁造平行实现”） | 职责改为：dts-admin 是组织、人员归属和授权范围的权威来源；platform 读取 dts-admin 数据，求出有效范围并对外提供；analytics 执行；dbt 只把组织树当来源，并维护“PJM `dept` 文本到 dts-admin `deptCode`”这一层例外映射。别名/历史名称是否进入 dts-admin 主数据，由 T01 决定 | README §4；T01/T02/T04；F3-TC11 |
| FR06 P0（F3 前置） | 部门键没有统一为 `deptCode`，组织编码和组织节点 ID 混用，详见 §4.1 | 同一部门在不同服务里可能是编码，也可能是 ID：授权匹配会失败；数字编码与节点 ID 撞值时，还可能被解析成另一个部门 | 按 D-F3-02 统一为 `deptCode`，作为独立前置修复，见 §4.1 | 新前置修复；T01/T02；F3-TC04/09/11/16 |
| FR07 P1 | 首批切片过大：8 项 Task 都按“全部入口均支持”编写。现场 7 号屏共 38 个组件、13 个查询，SQL 由浏览器提交 | T03 工作量被放大；真正的成本在 T05 的组件改绑定，草稿没有估算依据 | 首批只放行两条路径：替代 13 个查询的服务端数据集，以及驾驶舱接口。受限账号访问受保护来源时，原生 SQL、MBQL、旧 Card、导出、预热一律拒绝，以后逐项开放。T01 先逐个列出 13 个查询的来源表、是否保留部门列和聚合方式，再估算 T04/T05 | T01/T03/T05 |
| FR08 P2 | R31 与 §1 写“匿名同一链接无法识别观看者”。实际公开屏接口已要求登录（`MetabaseAuth.requireUser`，[L844](../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/web/rest/PublicResource.java#L844)），但驾驶舱公开接口只检查链接条件，不检查 `screenPermissionService.canRead`；屏数据接口检查（[L216](../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/web/rest/PublicResource.java#L216)） | 按“匿名”设计会多做一套；公开驾驶舱接口少了一道屏权限 | R31 改为“公开链接按真实观看者授权”；在证据表中记录驾驶舱公开接口缺少 `canRead` | README §1/§2；T05；F3-TC13 |
| FR09 P2 | 测试方案 20 个用例中 17 个标 P0；正文大量“不表示/不代表/不能”式的防御性措辞 | 优先级失去区分度；开发难以直接从文档中提取要求 | P0 只保留越权类（TC01/03/05/06/07/08/09/13），其余降为 P1；验证边界的声明集中到一节，正文只写要求 | 测试方案、README、各 Task |

### 4.1 部门键现状核对（FR06）

核对目标是 D-F3-02：admin、platform、Keycloak 统一用 `deptCode` 管理部门。按源码，**目前没有统一**：

| 位置 | 现状 | 证据 |
|---|---|---|
| dts-admin 组织 | MDM 同步来的组织有 `deptCode`；在 DTS 里手工新建的组织不设 `deptCode`，只有节点 ID | [OrganizationService.create](../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/OrganizationService.java#L199) |
| Keycloak 用户属性 `dept_code`（即 JWT 和 `X-DTS-Dept-Code` 的来源） | MDM 同步写组织编码；在 DTS 里按组选部门时写**组织节点 ID**。代码注释写明“dept_code 有两种写法” | [AdminUserService L2269](../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/user/AdminUserService.java#L2269)、[ensureDeptCodeAttribute](../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/user/AdminUserService.java#L2490) |
| Keycloak 组 | 组属性只有 `dts_org_id`（节点 ID），不带 `deptCode` | [buildGroupAttributes](../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/OrganizationService.java#L718) |
| dts-admin 用户镜像 `admin_keycloak_user.dept_code` | 先按编码查，查不到再按 ID 查，规整为编码；组织没有编码时保留 ID。数字编码与另一组织的 ID 相同时可能解析错 | [mirrorDepartment](../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/user/AdminUserService.java#L2273) |
| dts-admin 授权 | `AdminRoleAssignment.scopeOrgId`、`AdminDataset.ownerOrgId` 都是节点 ID | [validateAssignment](../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/web/rest/AdminApiResource.java#L7679) |
| platform 资产归属 | 拿请求头里的值与 `ownerDeptCode` 做字符串比较，不做 ID/编码换算 | [AssetPermissionService L133](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/permission/AssetPermissionService.java#L133) |
| platform 组织可见性 | 编码和 ID 都当作有效键收录；注释说 ABAC 用节点 ID 作部门标识；组织树缓存 5 分钟 | [OrganizationVisibilityService L112](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/security/OrganizationVisibilityService.java#L112)、[L47](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/security/OrganizationVisibilityService.java#L47)、[L22](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/security/OrganizationVisibilityService.java#L22) |
| analytics | 资产登记等处用 `PlatformContext.dept()`，优先读可伪造的 `X-DTS-Dept`（FR01） | [AnalyticsAssetAccessRegistrar](../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/AnalyticsAssetAccessRegistrar.java#L31) |

结论：组织和人员都来自 MDM 的环境里，事实上用的是 `deptCode`。只要有在 DTS 手工维护的组织或用户，或者两种来源混用，同一部门就会以两种键出现。

修复建议（独立前置修复，先于 F3 的 T02）：

1. dts-admin：手工新建组织时必须带 `deptCode`（填写或按规则生成，全局唯一）；`ensureDeptCodeAttribute` 改为写组织编码，不再写 ID；Keycloak 组属性增加 `dept_code`。
2. 存量处理：只读统计现场数据——`dept_code` 为纯数字且与某个组织 ID 相同的 Keycloak 用户、没有 `deptCode` 的组织、platform 中按 ID 记录的 `ownerDeptCode`/DEPT 授权。迁移方案经确认后，走正式交付执行。
3. `scopeOrgId`、`ownerOrgId` 可以继续作为 dts-admin 内部外键；凡是对外提供的部门范围（含平台 policy 契约），一律转换为 `deptCode`。
4. platform 去掉“编码或 ID 都可以”的兼容匹配，过渡期只在 dts-admin 一处做 ID→编码转换。
5. 组织树 5 分钟缓存写入 R28 的生效边界。

## 5. 草稿修订清单

| 文件 / 位置 | 修订 |
|---|---|
| README §1 | 首批范围按 FR07 收窄；匿名表述按 FR08 修正 |
| README §2 | 新增 D-F3-01；R31 按 FR08 修改 |
| README §3 | E01 改为已确认的源码事实；新增驾驶舱 API、公开驾驶舱 API、单例共享字段三项证据 |
| README §4 | 职责改为 dts-admin 主数据权威 → platform 读取并提供范围 → analytics 执行 → dbt 消费；关键设计要求第 1 条写定结构化范围契约 |
| T01 | 增加：驾驶舱入口、13 个查询的逐项清单、权限键与 ID 转换点、`scopeOrgId` 能否作为部门数据范围、别名主数据归属 |
| T02 | 以 FR04 的结构化范围契约为核心产出；数据来源为 dts-admin |
| T03 | 首批只做两条放行路径，其余拒绝；增加 FR03 的请求内数据约束 |
| T04 | 映射职责按 FR05 修改；去掉 dbt 自建组织字典 |
| 新增前置修复 | FR01 身份头伪造，独立于 F3 的状态，修复后再回归 F2 密级用例 |
| 新增前置修复 | FR06 部门键统一为 `deptCode`（dts-admin 写入口、Keycloak 属性、存量迁移、platform 匹配），见 §4.1；2026-10-26 已立为 [F4 全平台统一部门编码](../features/F4-全平台统一部门编码/README.md)，按完整统一实施，§4.1 中“下一版本再删兼容代码”的建议由 F4 取代，兼容代码在本期删除 |
| 测试方案 | 按 FR09 调整优先级；TC03 增加 `X-DTS-Classification` 伪造；TC05 写明驾驶舱及其公开接口；TC08 增加驾驶舱并发双账号 |

落实情况（2026-10-26）：上表修订已写入 [F3 README](../features/F3-同一大屏按部门显示数据/README.md)、八项 Task 与 [F3 测试方案](f3-test-plan.md)；FR01 仍作独立修复，FR06 由 F4 处理。同时按用户决定增加：数据范围按角色确定（研究所领导、研究所数据管理员看全所）、本地部门人员显示“本部门暂无数据”、部门变更后撤销会话、F3 现场启用以 F4 升级完成为前提、不修改 PKI 登录。

## 6. 建议顺序

FR01 修复与复现 → F4（FR06：现场只读画像与 `deptCode` 统一，F3 编码在 F4/T04 之后开始）→ T01（含 D-F3-01/02 落地、FR04 决定、入口与查询清单）+ T06 → 按收窄后的切片重新估算 → T02/T04 → T03/T05 → T08 首条真实集成 → T07 → T08 正式验收。

## 7. 本轮验证边界

本次只做静态读码和文档核对。FR01 的 Traefik 透传行为依据的是配置与 Traefik v3.5.2 的转发鉴权语义，尚未在 84.99 实测；其余发现均来自源码，F3 功能测试、构建、交付包、部署和页面验收均为 NOT_RUN。本次没有修改任何代码符号，未运行 GitNexus impact；进入编码前，按 T01 的要求对实际要改的符号逐项做影响分析。
