# T03：人员部门与 Keycloak 属性只写编码

类型：dts-admin 后端与 admin-webapp 开发（含单元与组件测试）；状态：**DRAFT**（待 T01 确定人员来源回填规则）；优先级：P0。
依赖：T01、T02（组织都有编码，本地部门可用）；存量人员来源回填由 T05 的迁移脚本执行。

## 目标

- 任何写入路径写进 Keycloak `dept_code` 的值都只能是启用组织的编码。
- 同一用户的部门值不再在编码和节点 ID 之间变化。
- 每个人员都有来源标记（`MDM` / `DTS`），部门维护权按 D36 确定。
- MDM 同步不自动接管同名的本地账号（D43）。
- 不修改 PKI 登录，不修改任何现有账号的登录名（D45）。

## 技术设计

- **人员来源标记**：
  - `admin_keycloak_user` 新增 `person_source varchar(8)`（`MDM` / `DTS`），收紧步骤（T05）设为 `NOT NULL`；
  - 写入时机：MDM 同步建出的账号为 `MDM`；在 DTS 新建的账号为 `DTS`；管理员确认同名账号是同一人时改为 `MDM`；
  - 存量由 T05 的迁移脚本按 T01 确定的规则回填；现有 `person_profile.last_source_type` 在代码中没有写入点（C90），不作依据。
- **部门维护权**（D36）：

  | 人员 | MDM 状态（`mdm_enabled`） | DTS 修改部门 | MDM 同步的部门值 |
  |---|---|---|---|
  | MDM 人员 | 启用 | 409 `PERSON_DEPT_MANAGED_BY_MDM` | 写入 |
  | MDM 人员 | 停用 | 允许 | 不覆盖 |
  | 本地人员 | — | 允许 | 不适用 |

  MDM 把停用人员改回启用时，部门改为 MDM 的值，记审计 `PERSON_DEPT_RECLAIMED_BY_MDM`（用户名、原部门、新部门）。能否登录仍按现有规则由 DTS 决定（C90），F4 不改。“MDM 已停用但仍可用”的人员，由管理员用用户管理现有的“账号状态 + 院级状态”筛选查找处理（`user-management.tsx`，提交 `595b18d3a`），F4 不另加机制。
- **写入**：
  - `AdminUserService.ensureDeptCodeAttribute`（C75，新建、更新、审批时调用）改为写组织的 `deptCode`；组织没有编码时返回 422 `ORG_CODE_REQUIRED`，组织已停用时返回 409 `ORG_DISABLED`；不再写 `String.valueOf(orgId)`；
  - 按上表判断部门维护权；
  - `refreshUserGroups` 只做读取时的格式整理，不再生成 ID 值；
  - `mirrorDepartment`（C80）删除“按 ID 再查一次”的分支，未识别的值记为待处理。
- **读取与回显**：另有两处后端在按编码查不到时改按组织 ID 查，一并删除，只按编码查；查不到的显示原值并标为未识别：
  - `AdminUserService.resolveOrganizationNames`（约第 716–726 行，把纯数字的部门值当作组织 ID 查名称）；
  - `PlatformDirectoryResource.summarizeUsers`（约第 155–170 行，platform 目录接口回显部门名称）。
- **同名冲突**（D43，`KeycloakUsernameAllocator.allocate`，由 `PersonnelImportService.java:239` 调用）：
  - 分配规则不变：同一人员编码沿用已有登录名；登录名空闲时用小写 ID；只差大小写的两个 MDM 人员是两个人，后一个加后缀（C92）。
  - 只改一处：登录名被占用、占用者没有人员编码时，现在会直接认领（`KeycloakUsernameAllocator.java:73-75`）。改为占用者 `person_source='MDM'` 才认领，并补写人员编码；占用者是本地人员或来源未回填时，不认领，返回冲突。`ensureFree` 中的同类逻辑一并修改。
  - MDM 同步收到冲突时，不新建、也不更新任何账号，跳过该人员，记 `PERSON_ID_CONFLICT`（人员 ID、被占用的登录名），在用户管理中列为待处理。
  - 管理员确认是同一人：经现有审批把该账号的来源改为 `MDM`、写入人员编码，下一次同步正常更新，记审计 `PERSON_CONFIRMED_AS_MDM`。不是同一人时由管理员手工处理（小概率，F4 不提供工具）。
- **授权数据**：`AdminRoleAssignment.scopeOrgId`、`AdminDataset.ownerOrgId` 保持内部外键；任何接口或审计详情需要输出部门时，一律换算为编码输出。
- **复用点**：组织查找沿用 `organizationRepository.findFirstByDeptCodeIgnoreCase`；MDM 状态沿用 `mdm_enabled`；确认同一人沿用现有审批；不新增用户部门表。

## UI 交互（`user-management.tsx`、`user-management.modal.tsx`、`user-detail.tsx`）

- 删除“组织 ID 作为 dept_code”的写入逻辑（第 258–260 行），以及按 ID 回显的两段旧逻辑（第 284–298 行、第 366–379 行）；
- 部门显示为“名称（编码）”，人员带来源标签（MDM / 本地）；
- MDM 人员在 MDM 启用时部门只读，提示“部门由 MDM 维护”；
- 部门下拉列出所有启用的 MDM 部门和本地部门；三员等账号可以不选；
- 用户列表顶部显示待处理的同名冲突数，点开后可选择“确认是同一人”，提交后进入审批；
- 保存失败时显示接口返回原因。

## 影响范围

`dts-admin`：`AdminUserService`（新建、更新、审批、快照同步、部门名称回显）、`PlatformDirectoryResource`、`KeycloakUsernameAllocator`、`KeycloakUserProvisioningService`、`KeycloakUserAttributesMapper`、`PersonnelImportService`、`AdminKeycloakUser`、Liquibase 新 changelog（列与审计资源字典登记）、`AdminApiResource` 中输出 `scopeOrgId` 的接口。`dts-admin-webapp`：`user-management.tsx`、`user-management.modal.tsx`、`user-detail.tsx`、`types/keycloak.ts`。修改前对 `ensureDeptCodeAttribute`、`mirrorDepartment`、`refreshUserGroups`、`KeycloakUsernameAllocator.allocate`、MDM 人员同步入口运行 GitNexus impact；这些方法处在用户审批与同步主流程上，预计为高风险，需先向用户报告。`KeycloakUsernameAllocatorTest` 中“占用者没有编码时可被认领”一项按新规则改写，并把注释和测试中“只差大小写用于标记部门变更”的说法更正为“两个人”（C92）。

## 验证

- 单元：
  - 新建、更新、审批三条路径写入的都是编码；组织无编码时 422，组织停用时 409；
  - 部门维护权三种情况的行为；MDM 重新启用时收回部门并留审计；
  - 分配器：同一人员编码沿用原登录名；只差大小写的两个 MDM 人员得到不同登录名；占用者为本地人员或来源未回填时报告冲突、不认领；占用者为没有人员编码的 MDM 人员时认领并补写编码；
  - 同步时遇到未知编码拒绝写入。
- 集成：
  - 先 MDM 同步，再在 DTS 编辑同一用户，再次 MDM 同步，三次之后 Keycloak `dept_code` 不变（C75 的回归用例）；
  - MDM 停用某人 → DTS 改部门 → 再次同步（仍停用），部门不被覆盖 → MDM 改为启用，部门被收回；
  - MDM 推送与本地账号同名的人员：本地账号不被修改，冲突被列出，确认同一人后下一次同步正常。
- 组件：用户管理对 MDM 人员（启用 / 停用）、本地人员、待处理冲突几种状态的显示和保存行为正确。
- 用例：F4-TC05、TC06、TC07、TC19、TC21。

## 完成标准

上述测试通过；全仓检索 `String.valueOf(orgId)` 以及 `dept_code` 与 `node.id` 的比较，结果为 0（检索命令写入 `it/`）；改动不包含 D45 列出的 PKI 文件。

## 实际结果

NOT_RUN。
