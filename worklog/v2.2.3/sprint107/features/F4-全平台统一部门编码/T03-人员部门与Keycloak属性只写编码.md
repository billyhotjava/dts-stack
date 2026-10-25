# T03：人员部门与 Keycloak 属性只写编码

类型：dts-admin 后端与 admin-webapp 开发（含单元与组件测试）；状态：**DRAFT**（待 T01 冻结 D36 细则：MDM 人员判定字段与接管规则）；优先级：P0。
依赖：T01、T02（组织都有编码，本地部门可用）。

## 目标

- 任何写入路径写进 Keycloak `dept_code` 的值都只能是启用组织的编码，包括 MDM 部门和本地部门。
- 同一用户的部门值不再在编码和节点 ID 之间变化。
- MDM 人员的部门只由 MDM 修改；本地人员（如实习生）可在 DTS 新建和维护部门。
- 本地人员后来进入 MDM 时，有确定的接管结果。

## 技术设计

- **写入**：
  - `AdminUserService.ensureDeptCodeAttribute`（C75，新建、更新、审批时调用）改为写组织的 `deptCode`；组织没有编码或已停用时拒绝，返回 422 `ORG_CODE_REQUIRED` 或 409 `ORG_PARENT_DISABLED`；不再写 `String.valueOf(orgId)`。
  - `refreshUserGroups` 只做读取时的规整，不再生成 ID 值。
  - `mirrorDepartment`（C80）删除“按 ID 再查一次”的分支，未识别的值记为待处理。
- **人员分类**（D36）：
  - 判定依据：该用户在最近一次 MDM 人员同步结果中存在，即为 MDM 人员。候选字段为 `person_profile.last_source_type = MDM`（C89），但该字段记录的是“最后一次来源”，T01 需确认 DTS 编辑是否会改写它；如会改写，则新增独立标记，不复用该字段。
  - MDM 人员：DTS 侧的更新请求如果改变部门，返回 409 `PERSON_DEPT_MANAGED_BY_MDM`；其他字段维护规则沿用现状。
  - 本地人员：在 DTS 新建（如实习生），部门可选任一启用的 MDM 部门或本地部门，可在 DTS 修改；三员、`opadmin`、服务账号可以不设部门。
- **MDM 同步**（`KeycloakUserProvisioningService`、`KeycloakUserAttributesMapper`，C75/C89）：
  - 只写编码，并校验编码存在于组织目录且在本所子树内（D42）；不存在时该人员同步失败并记录原因，不写入未知编码；
  - 接管：遇到同用户名的本地人员时，转为 MDM 人员，部门改为 MDM 值，记录审计 `PERSON_TAKEN_OVER_BY_MDM`（用户名、原部门、新部门），并在用户详情中显示“已由 MDM 接管”；
  - 接管只按用户名匹配是否足够（是否还需核对工号或证件号），由 T01 确认。
- **授权数据**：`AdminRoleAssignment.scopeOrgId`、`AdminDataset.ownerOrgId` 保持内部外键；任何接口或审计详情需要输出部门时，一律换算为编码输出。
- **复用点**：组织查找沿用 `organizationRepository.findFirstByDeptCodeIgnoreCase`；人员来源沿用 `PersonSourceType`；不新增用户部门表。

## UI 交互（`user-management.modal.tsx`、`user-detail.tsx`）

- 删除“组织 ID 作为 dept_code”的写入逻辑（第 258–260 行），以及按 ID 回显的两段兜底（第 284–298 行、第 366–379 行）；
- 部门显示为“名称（编码）”，并带来源标签（MDM / 本地）；
- MDM 人员的部门控件只读，提示“部门由 MDM 维护”；
- 新建或编辑本地人员时，部门下拉列出所有启用的 MDM 部门和本地部门；三员等账号可以不选；
- 已被 MDM 接管的人员显示“已由 MDM 接管”及接管时间；
- 保存失败时显示接口返回原因。

## 影响范围

`dts-admin`：`AdminUserService`（新建、更新、审批、快照同步）、`KeycloakUserProvisioningService`、`KeycloakUserAttributesMapper`、`PersonnelImportService`、`AdminApiResource` 中输出 `scopeOrgId` 的接口。`dts-admin-webapp`：`user-management.modal.tsx`、`user-detail.tsx`、`types/keycloak.ts`。修改前对 `ensureDeptCodeAttribute`、`mirrorDepartment`、`refreshUserGroups` 运行 GitNexus impact；这些方法处在用户审批主流程上，预计为高风险，需先向用户报告。

## 验证

- 单元：
  - 新建、更新、审批三条路径写入的都是编码；组织无编码时 422，组织停用时 409；
  - MDM 人员改部门时 409；本地人员改部门成功；
  - 同步时遇到未知编码或子树外编码，拒绝写入。
- 集成：
  - 先 MDM 同步，再在 DTS 编辑同一用户，再次 MDM 同步，三次之后 Keycloak `dept_code` 不变。这是 C75 中值来回变化问题的回归用例。
  - 在 DTS 新建一名实习生并分配本地部门，随后 MDM 推送同名人员：接管成功，部门变为 MDM 值，审计记录完整。
- 组件：弹窗对 MDM 人员、本地人员、已接管人员三种状态的显示和保存行为正确。
- 用例：F4-TC05、TC06、TC07、TC19。

## 完成标准

上述测试通过；全仓检索 `String.valueOf(orgId)` 以及 `dept_code` 与 `node.id` 的比较，结果为 0（检索命令写入 `it/`）。

## 实际结果

NOT_RUN。
