# F5 全平台统一部门编码（V225-F5）

> 当前复核状态为 **STAGE1_DONE（`4f6238c41` 二轮复核，待阶段 2–4 升级演练与验收）**。一轮发现的 `dryRun` 写事务、`COMPLETE` 严格模式及跨服务冲突盘点均已闭环（`DeptCodeUnificationPostgresIT` 真实事务代理验证零写入；`dts-platform`/`dts-analytics`/`dts-ingestion` 新增只读 `GET /api/internal/dept-unification/audit-summary` 及 `bin/dts-dept-code-unify.sh audit-all`）。下文保留原交付和验证记录，详见 [二轮复核报告](../../review/20261202-v2-gap-review-4f6238c41.md)。

- **稳定标识**：`V225-F5`（承接 `v2.2.4/sprint-110-202611-open-mdm-api/features/F10-全平台统一部门编码/` S1–S4 与原 `Sprint107/F4` 规则 `D33–D45`、`R36–R44`）
- **归属**：[Sprint 113](../../README.md)
- **分支 / 基线 SHA**：`v2.2.5`（基于 `d4620cc7e`）
- **架构原则**：
  1. **纯状态拉取解耦（State-Pull）**：各模块仅写自有库，消费方通过只读目录 API 拉取并校验权威部门编码，零跨库写入。
  2. **功能极简与零破坏兼容**：保留全部既有菜单、已审批调部门回归链路、`dts-admin` / `dts-platform` 原构造与契约，以及既有 PKI 证书登录、证书绑定与登录名（严格遵守 **D45**）。
  3. **兼容期与正式收紧一致（P1/P2）**：读写与鉴权共用同一套标准编码 / 旧节点 ID 判定规则；重号冲突一律显式拒绝并登记；MDM 状态缺失或未知时不得夺回部门维护权；按行回退遵守整行原子比较。

## 交付资产总览（S1–S4）

| Story | 承接内容 | 核心交付文件 | 状态（阶段 1：源码与测试） |
|---|---|---|---|
| **S1 组织与人员部门编码收口** | 全局大小写不敏感唯一 `deptCode`、本地 `DTS-` 前缀与 `DTS-UNASSIGNED`、P1 兼容期重号冲突拒绝（`DEPT_CODE_AMBIGUOUS_COLLISION`）、P2 MDM 状态缺失/未知不夺回维护权与 D36 停用/恢复规则、组织/人员/Keycloak/审批/目录全入口统一收口 | [DepartmentCodePolicy.java](../../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/dept/DepartmentCodePolicy.java)、[DepartmentCodeException.java](../../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/dept/DepartmentCodeException.java)、[DepartmentAuthorityResolver.java](../../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/dept/DepartmentAuthorityResolver.java)、[OrganizationRepository.java](../../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/repository/OrganizationRepository.java)、[OrganizationService.java](../../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/OrganizationService.java)、[MdmGatewayService.java](../../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/mdm/MdmGatewayService.java)、[PersonnelImportService.java](../../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/personnel/PersonnelImportService.java)、[KeycloakUserProvisioningService.java](../../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/personnel/KeycloakUserProvisioningService.java)、[AdminUserService.java](../../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/user/AdminUserService.java)、[AdminApiResource.java](../../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/web/rest/AdminApiResource.java)、[ScreenAuthDirectoryResource.java](../../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/web/rest/platform/ScreenAuthDirectoryResource.java)、[ModelingDirectoryResource.java](../../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/web/rest/platform/ModelingDirectoryResource.java) | **完成（单测与回归通过）** |
| **S2 目录鉴权与业务写入校验** | 口令登录与 `/pki-session` 共用身份确认后的 `SessionDepartmentValidator`（不改 D45 证书认证/绑定/登录名）；`CurrentUserDeptResolver` 统一 `X-DTS-Dept-Code` / JWT `dept_code` 解析、目录复核、防伪造头与写入口 `DEPT_CODE_UNKNOWN` / `DEPT_CODE_AMBIGUOUS_COLLISION` 校验；`GET /api/directory/orgs/validate` | [SessionDepartmentValidator.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/security/SessionDepartmentValidator.java)、[CurrentUserDeptResolver.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/security/CurrentUserDeptResolver.java)、[KeycloakAuthResource.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/web/rest/KeycloakAuthResource.java)、[ForwardAuthResource.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/web/rest/ForwardAuthResource.java)、[SecurityUtils.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/security/SecurityUtils.java)、[AuthInfoResource.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/web/rest/AuthInfoResource.java)、[DirectoryResource.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/web/rest/DirectoryResource.java)、[AdminDirectoryGateway.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/admin/gateway/directory/AdminDirectoryGateway.java)、[CatalogResourceHelper.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/web/rest/catalog/CatalogResourceHelper.java)、[WorkbenchResource.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/web/rest/WorkbenchResource.java)、[SecurityPolicyResource.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/web/rest/SecurityPolicyResource.java) | **完成（单测与回归通过）** |
| **S3 只读冲突盘点、按行迁移与按行原子回退** | Liquibase `20261202_02` 两张状态/按行日志表；`report` 只读盘点（缺失编码、全局重码含仅大小写重复、旧 ID 与编码重号、本地同名冲突、MDM 停用但 DTS 启用）；`migrate` 支持 `dryRun` 与幂等重跑；`rollback` 严守 P1 按行整行原子比较（任一迁移列被业务改过则整行标 `SKIPPED_MODIFIED` 不拆行）；`complete` 冲突门禁（未清零返回 409）；`ops-config` 内嵌只读状态与冲突预览卡片（无新菜单、Chrome 95 兼容）；正式离线 CLI 脚本 | [20261202_02_dept_code_unification_state.xml](../../../../../source/dts-admin/src/main/resources/config/liquibase/changelog/20261202_02_dept_code_unification_state.xml)、[AdminDeptUnificationState.java](../../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/domain/AdminDeptUnificationState.java)、[AdminDeptMigrationRowLog.java](../../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/domain/AdminDeptMigrationRowLog.java)、[DeptCodeUnificationService.java](../../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/dept/DeptCodeUnificationService.java)、[DeptCodeUnificationResource.java](../../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/web/rest/DeptCodeUnificationResource.java)、[ops-config.tsx](../../../../../source/dts-admin-webapp/src/admin/views/ops-config.tsx)、[adminApi.ts](../../../../../source/dts-admin-webapp/src/admin/api/adminApi.ts)、[types.ts](../../../../../source/dts-admin-webapp/src/admin/types.ts)、[bin/dts-dept-code-unify.sh](../../../../../bin/dts-dept-code-unify.sh) | **完成（单元 + PG 17.6 实库集成 + tsc/bash 校验通过）** |
| **S4 混合数据回归测试与追溯文档** | 覆盖 F10 核心规则与 `F4-TC01–TC23` 的本机单元与 PostgreSQL 17.6 Testcontainers 测试套件 + 本追溯文档 | [DepartmentAuthorityResolverTest.java](../../../../../source/dts-admin/src/test/java/com/yuzhi/dts/admin/service/dept/DepartmentAuthorityResolverTest.java)、[DeptCodeUnificationServiceTest.java](../../../../../source/dts-admin/src/test/java/com/yuzhi/dts/admin/service/dept/DeptCodeUnificationServiceTest.java)、[DeptCodeUnificationPostgresIT.java](../../../../../source/dts-admin/src/test/java/com/yuzhi/dts/admin/service/dept/DeptCodeUnificationPostgresIT.java)、[SessionDepartmentValidatorTest.java](../../../../../source/dts-platform/src/test/java/com/yuzhi/dts/platform/security/SessionDepartmentValidatorTest.java)、[CurrentUserDeptResolverTest.java](../../../../../source/dts-platform/src/test/java/com/yuzhi/dts/platform/security/CurrentUserDeptResolverTest.java) | **本机测试完成；84.99 / 25.38 升级演练与页面验收待后续阶段执行** |

## `F10` / `F4-TC01–TC23` 追溯矩阵

> 依据 [F10 README](../../../../v2.2.4/sprint-110-202611-open-mdm-api/features/F10-全平台统一部门编码/README.md) 与 [原 F4 测试方案](../../../../v2.2.3/sprint107/it/f4-test-plan.md) 对齐；本机未覆盖的现场/跨容器演练用例诚实标为待阶段 2–4 执行。

| 用例编号 | 覆盖维度 | 本轮实现落点与本机验证用例 | 阶段 1 状态 |
|---|---|---|---|
| **F4-TC01、TC20** | MDM 推送合法/非法/`DTS-` 前缀/超长编码过滤、保留未推组织、保护本地组织、Keycloak 组 `dept_code` 属性 | `OrganizationService.syncFromMdm` + `DepartmentCodePolicy`；`DepartmentAuthorityResolverTest`、`OrganizationServiceDeleteGuardTest` | **PASSED（本机单测）** |
| **F4-TC02、TC03** | MDM 组织只读与编码不可变（409 `DEPT_CODE_IMMUTABLE`）、本地部门 `DTS-` 自动生成/校验、大小写不敏感全局唯一（409 `DEPT_CODE_DUPLICATE`） | `DepartmentAuthorityResolver` + `OrganizationService` + `AdminApiResource`；`DepartmentAuthorityResolverTest` | **PASSED（本机单测）** |
| **F4-TC04** | `/api/admin/platform/orgs` 与目录节点输出 `deptCode, name, parentCode, status, masterSource, id` | `AdminApiResource.toOrgVM`、`AdminDirectoryGateway.OrgNode`；`PlatformDirectoryResourceTest`、`AdminDirectoryGatewayTest` | **PASSED（本机单测）** |
| **F4-TC05、TC06、TC07** | 新建/更新/审批写入口统一采用标准编码、无编码/停用组织拒绝、MDM 启用人员禁止 DTS 改部门（409 `PERSON_DEPT_MANAGED_BY_MDM`）、本地/非 MDM 人员与三员账号保留 | `AdminUserService`、`KeycloakUserProvisioningService`、`DepartmentAuthorityResolver`；`AdminUserServiceDepartmentMirrorTest`、`AdminUserServiceResolveDepartmentsTest`、`KeycloakUserProvisioningServiceTest` | **PASSED（本机单测）** |
| **F4-TC08、TC09** | Forward-Auth 与登录会话（口令 + `/pki-session`）共用目录校验、只读拉取不触发 `POST /orgs/sync`、防伪造 `X-DTS-Dept-Code`、重号与未知/停用 fail-closed、D45 PKI 路径不变 | `SessionDepartmentValidator`、`CurrentUserDeptResolver`、`KeycloakAuthResource`、`ForwardAuthResource`；`SessionDepartmentValidatorTest`、`CurrentUserDeptResolverTest`、`KeycloakAuthResourceTest`、`KeycloakAuthResourceSessionContractTest`、`ForwardAuthResourceTest` | **PASSED（本机单测；Traefik/真实 PKI 见阶段 4）** |
| **F4-TC10、TC11** | 写入口校验 `DEPT_CODE_UNKNOWN`（422）与 `DEPT_CODE_AMBIGUOUS_COLLISION`（409）、`GET /api/directory/orgs/validate`、大屏/建模目录统一兼容判定 | `CurrentUserDeptResolver.requireValidWritableDept`、`DirectoryResource`、`ScreenAuthDirectoryResource`、`ModelingDirectoryResource`；`CurrentUserDeptResolverTest`、`DirectoryResourceTest`、`ScreenAuthDirectoryResourceTest`、`ModelingDirectoryResourceTest` | **PASSED（本机单测）** |
| **F4-TC12、TC13、TC14、TC15、TC22** | 只读 `report` 混合冲突盘点（缺失编码、全局/大小写重码、旧 ID 与编码重号、本地重名、MDM 停用但 DTS 启用）、`dryRun`、幂等 `migrate`、冲突未解阻止 `complete`（409）、`COMPLETE` 后拒绝旧数字 ID | `DeptCodeUnificationService`、`DeptCodeUnificationResource`、`20261202_02_dept_code_unification_state.xml`、`bin/dts-dept-code-unify.sh`；`DeptCodeUnificationServiceTest`、`DeptCodeUnificationPostgresIT`（PostgreSQL 17.6） | **PASSED（本机 PG 17.6；真实 Keycloak realm 与多库停写演练见阶段 3）** |
| **F4-TC17** | P1 按行原子回退：迁移后业务未改的行完整恢复，迁移列被业务改过的行整行跳过并报告 `SKIPPED_MODIFIED` | `DeptCodeUnificationService.rollback`；`DeptCodeUnificationServiceTest`、`DeptCodeUnificationPostgresIT`（PostgreSQL 17.6） | **PASSED（本机 PG 17.6）** |
| **F4-TC19、TC21** | 本地重名冲突 `PERSON_ID_CONFLICT` 不覆写、P2 MDM 状态缺失/未知不夺回维护权、D36 MDM 停用期间 DTS 可维护且恢复启用时审计 `PERSON_DEPT_RECLAIMED_BY_MDM` | `MdmGatewayService.statusToLifecycle`、`DepartmentCodePolicy.evaluateMdmDepartmentAuthority`、`PersonnelImportService`、`KeycloakUserProvisioningService.provisionWithoutDepartmentChange`；`DepartmentAuthorityResolverTest`、`PersonnelImportServiceTest` | **PASSED（本机单测）** |
| **F4-TC16、TC18、TC23** | 84.99 ARM64 备份副本升级演练、跨库重复授权清理、Chrome 95 与真实证书登录端到端页面走查 | 已通过 `bin/dts-dept-code-unify.sh` 与 `ops-config.tsx`（Chrome 95 兼容校验通过）做好入口准备 | **NOT_RUN（需阶段 2–4 远程 ARM64 构建、备份副本演练与真实页面验收）** |

## 四阶段验证结果（按 `AGENTS.md` 严格分阶段汇报）

1. **阶段 1：源码与本机测试（已完成）**
   - **`dts-admin` 核心功能 + PostgreSQL 17.6 实库集成 + 相关回归（15 个测试类）**：
     - 命令：`TESTCONTAINERS_RYUK_DISABLED=true mvn -f source/dts-admin/pom.xml -B test -Dtest="DepartmentAuthorityResolverTest,DeptCodeUnificationServiceTest,DeptCodeUnificationPostgresIT,OrganizationServiceDeleteGuardTest,PersonnelImportServiceTest,KeycloakUserProvisioningServiceTest,AdminUserServiceDepartmentMirrorTest,AdminUserServiceResolveDepartmentsTest,UserDepartmentRepairServiceTest,ScreenAuthDirectoryResourceTest,ModelingDirectoryResourceTest,PlatformDirectoryResourceTest,PortalMenuSeedDefaultsContractTest,JdbcWriteTransactionArchitectureTest,MdmGatewayServicePartialValidationTest"`
     - 结果：**BUILD SUCCESS — 125 / 125 通过（Failures: 0, Errors: 0, Skipped: 0）**。其中本轮新增：
       - `DepartmentAuthorityResolverTest`：7 / 7
       - `DeptCodeUnificationServiceTest`：3 / 3
       - `DeptCodeUnificationPostgresIT`（真实 PostgreSQL 17.6 + 全量 Liquibase `master.xml`）：1 / 1
   - **`dts-admin` 全量 Surefire 回归**：
     - 命令：`TESTCONTAINERS_RYUK_DISABLED=true mvn -f source/dts-admin/pom.xml -B test`
     - 结果：**499 / 500 通过**；唯一失败项为 `v2.2.5` 基线（`d4620cc7e`）既有未相关用例 `PortalMenuImplementationOrderSeedContractTest.migrationSeedHashMatchesSeedFileBytes`（`portal_menu_seed.json` 哈希漂移；本轮未修改任何菜单种子或菜单契约文件，`PortalMenuSeedDefaultsContractTest` 全部通过）。
   - **`dts-platform` 全量编译与定向测试（13 个测试类）**：
     - 命令：`TESTCONTAINERS_RYUK_DISABLED=true mvn -f source/dts-platform/pom.xml -B test-compile test -Dtest="SessionDepartmentValidatorTest,CurrentUserDeptResolverTest,KeycloakAuthResourceTest,KeycloakAuthResourceSessionContractTest,ForwardAuthResourceTest,DirectoryResourceTest,AdminDirectoryGatewayTest,AdminDirectoryIdentityTest,AdminReleaseDutyDirectoryAdapterTest,CatalogResourceHelperSourceIdentityTest,CatalogResourceHelperUnassignedDomainTest,WorkbenchLeaderOverviewServiceTest,WorkbenchRoleResolverTest"`
     - 结果：**BUILD SUCCESS — 81 / 81 通过（Failures: 0, Errors: 0, Skipped: 0）**。其中本轮新增：
       - `SessionDepartmentValidatorTest`：3 / 3
       - `CurrentUserDeptResolverTest`：2 / 2
   - **`dts-admin-webapp` 类型检查与 Chrome 95 语法核验**：
     - `corepack pnpm@10.28.0 --dir source/dts-admin-webapp exec tsc --noEmit`：通过（exit 0）。
     - 改动文件（`types.ts`、`adminApi.ts`、`ops-config.tsx`）禁用语法检查（`Object.groupBy`/`toSorted`/`toReversed`/`findLast`/`structuredClone`/`:has()`/`@container`/`eval`）：零命中。
   - **CLI 迁移脚本校验**：
     - `bash -n bin/dts-dept-code-unify.sh` 与 `bin/dts-dept-code-unify.sh --help`：通过（exit 0，可执行权限 `-rwxr-xr-x`）。
2. **阶段 2：正式构建 / 交付包（未执行）**
   - 本轮未修改 `imgversion.conf`，待合并提交后在旧鲲鹏 `116.204.25.38` 按仓库正式入口执行 ARM64 镜像构建。
3. **阶段 3：容器部署（未执行）**
   - 待阶段 2 正式 ARM64 镜像与交付包产出后，在隔离备份副本完成 `bin/dts-dept-code-unify.sh audit-all/migrate/rollback/complete` 升退演练，再按授权推进 `116.204.25.38:/data/dts-stack` 部署。
4. **阶段 4：真实页面与业务验收（未执行）**
   - 待阶段 3 部署完成后在 Chrome 95 与真实 PKI 证书登录环境下验证：管理端 `ops-config` 部门编码统一状态预览、手工调部门审批联动、大屏/目录/资产/工作台统一部门归属与旧会话失效行为（TC16/18/23）。

## 剩余工作与验收

阶段一源码与 PG 17.6 实库测试已收口；后续在 `116.204.25.38` 正式包隔离副本演练 `audit-all`、迁移与回退，并完成真实 Chrome 95 与 PKI 证书验收。 [Sprint 113 补齐计划](../../remaining-work.md#3-f2f6-核心能力剩余清单)
