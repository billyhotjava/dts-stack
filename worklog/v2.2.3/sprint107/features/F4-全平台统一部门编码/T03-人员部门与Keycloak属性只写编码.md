# T03：人员部门与 Keycloak 属性只写编码

类型：dts-admin 后端与 admin-webapp 开发（含单元与组件测试）；状态：**DRAFT**（待 T01 确定本地用户名规则、豁免清单与人员来源回填规则）；优先级：P0。
依赖：T01、T02（组织都有编码，本地部门可用）；存量人员来源回填由 T05 执行，关联与换名由 T09 执行。

## 目标

- 任何写入路径写进 Keycloak `dept_code` 的值都只能是启用组织的编码，包括 MDM 部门和本地部门。
- 同一用户的部门值不再在编码和节点 ID 之间变化。
- 每个人员都有明确的来源（`MDM` / `DTS`），部门维护权按 D36 确定，并随 MDM 状态切换。
- 本地人员与 MDM 人员不会因登录名相同而被自动合并；同名判断以人员 ID（`person_code`）为准，在生成登录名之前完成（D43）。

## 技术设计

- **人员来源标记**：
  - `admin_keycloak_user` 新增 `person_source varchar(8) not null`（`MDM` / `DTS`）和 `linked_to_username varchar(255)`（T09 使用）；
  - 写入时机：MDM 同步建出的账号为 `MDM`；在 DTS 新建的账号为 `DTS`；同名冲突确认为同一人时改为 `MDM`；
  - 存量回填由 T05 按 T01 确定的规则执行，不在 Liquibase 中按默认值猜测；
  - 现有 `person_profile.last_source_type` 在代码中没有写入点（C90），不作依据。
- **部门维护权**（D36，规则见 F4 README §4）：

  | 人员 | MDM 状态（`mdm_enabled`） | 部门由谁维护 | DTS 修改部门 | MDM 同步的部门值 |
  |---|---|---|---|---|
  | MDM 人员 | 启用 | MDM | 409 `PERSON_DEPT_MANAGED_BY_MDM` | 写入 |
  | MDM 人员 | 停用（如返聘时 DTS 已启用） | DTS | 允许 | 不覆盖 |
  | 本地人员 | — | DTS | 允许 | 不适用 |

  MDM 把停用人员重新改为启用时，部门改为 MDM 的值，记审计 `PERSON_DEPT_RECLAIMED_BY_MDM`（用户名、原部门、新部门）。能否登录仍由 DTS 决定，沿用现有规则：MDM 状态只同步到 `mdm_enabled`，MDM 新建的账号先禁用，由管理员在 DTS 中启用（C90）。F4 不改这条规则。
- **写入**：
  - `AdminUserService.ensureDeptCodeAttribute`（C75，新建、更新、审批时调用）改为写组织的 `deptCode`；组织没有编码时返回 422 `ORG_CODE_REQUIRED`，组织已停用时返回 409 `ORG_DISABLED`；不再写 `String.valueOf(orgId)`；
  - 按上表判断部门维护权，由 MDM 维护时拒绝修改；
  - `refreshUserGroups` 只做读取时的格式整理，不再生成 ID 值；
  - `mirrorDepartment`（C80）删除“按 ID 再查一次”的分支，未识别的值记为待处理。
- **本地用户名**（D43）：
  - 在 DTS 新建人员时，用户名必须符合 T01 确定的本地用户名规则，否则返回 422 `USERNAME_NAMESPACE`。规则同时排除分配器的后缀格式（`.<36 进制>` 结尾），并且转小写后不得等于任何已有的人员编码；
  - 三员、运维、服务账号列入固定豁免清单；
  - 存量本地账号不改名，同名冲突按下一条处理。
- **用户名分配器** `KeycloakUsernameAllocator.allocate`（C91，由 `PersonnelImportService.java:239` 调用）：
  - 现状：先按人员编码找已有账号；找不到时用小写 ID 作登录名；登录名被占用时，占用者没有人员编码就直接认领，人员编码不同就加后缀（`KeycloakUsernameAllocator.java:61-79`）。
  - 改为在分配之前判断同名冲突，判断依据是人员 ID（区分大小写）：
    - 已有账号的 `person_code` 与本次 ID 相同 → 同一人，沿用其登录名；
    - 登录名空闲 → 使用小写 ID；
    - 占用者 `person_source='MDM'` 且人员编码不同（只差大小写）→ 沿用现有后缀规则；
    - 占用者 `person_source='DTS'`，或没有人员编码、也不是 MDM 人员 → 冲突，不分配，返回给调用方按下一条处理。
  - 删除“没有人员编码就直接认领”的分支。`person_source` 回填完成前（T06 第 1 步部署之后、第 6 步回填完成之前），没有来源标记的占用者一律按本地人员处理。
  - 用户名比较统一转小写；后缀推导、长度上限 64 保持不变；`ensureFree` 中的同类认领逻辑一并按上述规则修改。
- **MDM 同步**（`KeycloakUserProvisioningService`、`KeycloakUserAttributesMapper`、`PersonnelImportService`，C75/C89）：
  - 只写编码，并校验编码存在于组织目录；不存在时该人员同步失败并记录原因，不写入未知编码；
  - 部门当前由 DTS 维护的 MDM 人员（MDM 停用），同步时不覆盖 `dept_code`；
  - 同名冲突：分配器报告冲突时，不新建、也不更新任何账号，跳过该人员，记 `PERSON_ID_CONFLICT`（人员 ID、被占用的登录名、占用者来源），在用户管理中列为待处理；
  - 管理员处理：`CONFIRM_SAME`（确认是同一人：`person_source` 改为 `MDM`，写入人员编码，部门改为 MDM 值，记审计 `PERSON_CONFIRMED_AS_MDM`）或 `REASSIGN_LOCAL`（不是同一人：经 T09 把本地人员换到新的本地用户名，原登录名腾出后由下一次 MDM 同步建立）。两种处理都走现有审批；
  - 迁移窗口打开期间（T06）不导入，由 T02 的暂缓导入统一处理。
- **人员部门修改**：迁移窗口打开期间，DTS 中修改人员部门返回 409 `MIGRATION_IN_PROGRESS`。
- **授权数据**：`AdminRoleAssignment.scopeOrgId`、`AdminDataset.ownerOrgId` 保持内部外键；任何接口或审计详情需要输出部门时，一律换算为编码输出。
- **复用点**：组织查找沿用 `organizationRepository.findFirstByDeptCodeIgnoreCase`；MDM 状态沿用 `mdm_enabled`；人工处理沿用现有审批流程；不新增用户部门表。

## UI 交互（`user-management.tsx`、`user-management.modal.tsx`、`user-detail.tsx`）

- 删除“组织 ID 作为 dept_code”的写入逻辑（第 258–260 行），以及按 ID 回显的两段备用逻辑（第 284–298 行、第 366–379 行）；
- 部门显示为“名称（编码）”，人员带来源标签（MDM / 本地）；
- MDM 人员在 MDM 启用时部门只读，提示“部门由 MDM 维护”；MDM 停用时部门可编辑，提示“MDM 已停用，部门由 DTS 维护”；
- 新建本地人员时就地校验用户名格式；部门下拉列出所有启用的 MDM 部门和本地部门；三员等账号可以不选；
- 用户列表顶部显示待处理的同名冲突数，点开后逐条选择“确认是同一人 / 更换本地用户名”，提交后进入审批；
- 保存失败时显示接口返回原因。

## 影响范围

`dts-admin`：`AdminUserService`（新建、更新、审批、快照同步）、`KeycloakUsernameAllocator`、`KeycloakUserProvisioningService`、`KeycloakUserAttributesMapper`、`PersonnelImportService`、`AdminKeycloakUser`、Liquibase 新 changelog（含 `PERSON_ID_CONFLICT`、`PERSON_CONFIRMED_AS_MDM`、`PERSON_DEPT_RECLAIMED_BY_MDM` 在审计资源字典中的登记）、`AdminApiResource` 中输出 `scopeOrgId` 的接口。`dts-admin-webapp`：`user-management.tsx`、`user-management.modal.tsx`、`user-detail.tsx`、`types/keycloak.ts`。修改前对 `ensureDeptCodeAttribute`、`mirrorDepartment`、`refreshUserGroups`、`KeycloakUsernameAllocator.allocate`、MDM 人员同步入口运行 GitNexus impact；这些方法处在用户审批与同步主流程上，预计为高风险，需先向用户报告。分配器的现有测试 `KeycloakUsernameAllocatorTest` 中“占用者没有编码时可被认领”一项按新规则改写。

## 验证

- 单元：
  - 新建、更新、审批三条路径写入的都是编码；组织无编码时 422，组织停用时 409；
  - 部门维护权表中三种情况的行为；MDM 重新启用时收回部门并留审计；
  - 本地用户名格式校验与豁免清单；带分配器后缀格式的、转小写后等于已有人员编码的本地用户名被拒；
  - 分配器：同一人员编码沿用原登录名；只差大小写的两个 MDM 人员编码得到不同登录名；占用者为本地人员、或没有人员编码且不是 MDM 人员时报告冲突，不分配、不认领；
  - 同步时遇到未知编码拒绝写入；遇到本地同名账号跳过并记冲突。
- 集成：
  - 先 MDM 同步，再在 DTS 编辑同一用户，再次 MDM 同步，三次之后 Keycloak `dept_code` 不变。这是 C75 中值来回变化问题的回归用例。
  - MDM 停用某人 → DTS 启用并改部门 → 再次同步（仍停用），部门不被覆盖 → MDM 改为启用，部门被收回。
  - MDM 推送与本地人员同名的记录（含本地账号没有人员编码的存量情况）：本地账号不被修改，冲突被列出；两种处理都能完成。
- 组件：用户管理对 MDM 人员（启用 / 停用）、本地人员、待处理冲突几种状态的显示和保存行为正确。
- 用例：F4-TC05、TC06、TC07、TC19、TC21。

## 完成标准

上述测试通过；全仓检索 `String.valueOf(orgId)` 以及 `dept_code` 与 `node.id` 的比较，结果为 0（检索命令写入 `it/`）。

## 实际结果

NOT_RUN。
