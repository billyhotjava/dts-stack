# F4：全平台统一部门编码

产品能力：DTS-DEPARTMENT-CODE-UNIFICATION；版本：v2.2.3；规划日期：2026-10-26。
状态：**DRAFT**；优先级：P0（F3 部门数据范围的前置条件）；负责人与排期待指派。
基线：本地同步副本 v2.2.3 `cfb56540b`；源码事实见 sprint README 账本 C75–C91（引用的源码文件在 `49d7f72ad` 上未变）。
来源：[F3 草稿复核](../../it/20261025-f3-draft-review.md) FR06 / §4.1，以及用户决定 D-F3-01、D-F3-02（2026-10-25）和 D33、D35、D36、D37、D41、D42、D43（2026-10-26）。

## 1. 目标

admin、platform、Keycloak、analytics、ingestion 中**所有部门引用都使用唯一、稳定的 `deptCode`**。编码有两个来源，分属互不重叠的编码空间：MDM 下发的本所组织用 MDM 编码；研究所在 DTS 中补充的本地部门用 DTS 本地编码。人员同样分为 MDM 人员和本地人员，各有确定的维护方。具体目标：

- 同一用户的部门值不再在编码和组织节点 ID 之间来回变化；
- v2.2.1 起各版本遗留的 ID 值全部换算为编码，换算可预览、可按批次回滚；
- 发布后不保留任何“编码或 ID 都认”的兼容逻辑；
- 本地人员与 MDM 人员不会因登录名相同而被误合并；本地人员转正时可以手动关联到 MDM 人员，并转移资产和授权；
- 研究所级组织主数据（MDM 本所数据加上 DTS 本地补充）的字段和规则确定到可以对外发布的程度，供 DTS 后续在所内为其他应用提供主数据服务。

完成标准是“不留缺陷”：不把兼容代码清理、存量值的人工处理或部分表迁移推到后续版本。

## 2. 决策

| ID | 决策 | 状态 | 依据 |
|---|---|---|---|
| D33 | 现场必须接入 MDM；DTS 后续在所内为其他应用提供主数据服务 | 用户已定（2026-10-26） | 用户指示 |
| D34 | 部门唯一键为 `deptCode`（即 D-F3-02）。组织节点 ID 只作 dts-admin 内部外键（`scope_org_id`、`owner_org_id`、父子关系），不出现在 Keycloak、令牌、请求头、其他服务的库表或对外接口中 | 用户已定（2026-10-25） | D-F3-02 |
| D41 | MDM 系统覆盖整个集团 / 公司 / 研究院，DTS 的范围是研究所（二级单位）。DTS 管理并对外提供的组织主数据，是 MDM 推送的本所数据加上 DTS 本地补充 | 用户已定（2026-10-26） | 用户指示 |
| D42 | MDM 只向 DTS 推送本所数据。同步不做范围过滤，只做一致性校验：MDM 组织应能挂到配置的本所根下，挂不上的计入同步报告。一次推送不能证明是完整的组织清单，所以推送数据中没有出现的 MDM 组织不自动停用，只列入同步报告，由管理员确认；只有 MDM 明确下发停用状态的组织才置为停用 | 用户已定（2026-10-26；未出现的组织只报告，2026-10-26） | 用户答复 |
| D35 | 组织按节点来源区分维护权。MDM 节点的编码、名称、上级只由 MDM 同步维护，DTS 中只能改本地属性（数据密级、联系人、说明）。DTS 可以新建本地部门（不常用）：本地部门只能位于本所根之下，可以多层嵌套，但从本所根到它的路径上只能有本地部门，不能挂在 MDM 部门之下。本地部门的名称、上级可以在 DTS 修改，编码创建后不可修改。MDM 同步不新建、不修改、不停用本地部门 | 用户已定（2026-10-26，层级选项 ②） | 用户答复 A |
| D36 | 人员分为两类，以 admin 新增的人员来源标记区分（`MDM` / `DTS`；现有 `person_profile.last_source_type` 在代码中无写入点，不作依据）。MDM 人员：MDM 状态为启用时，部门由 MDM 维护，DTS 中只读；MDM 状态为停用而在 DTS 中启用（如返聘）时，部门改由 DTS 维护；MDM 重新启用该人员时收回部门维护权，部门改为 MDM 的值，并记录审计。能否登录仍按现有规则由 DTS 决定，MDM 状态只同步到 `mdm_enabled` 供查看（C90）。本地人员：在 DTS 新建（如实习生），部门可选任一启用的 MDM 部门或本地部门，并可在 DTS 修改；三员、运维、服务账号属于本地人员，可以不设部门 | 用户已定（2026-10-26，返聘选项 ②） | 用户答复 2、B |
| D43 | MDM 人员的 ID 是 MDM 的 `userCode`，区分大小写，保存在 `admin_keycloak_user.person_code`。Keycloak 登录名由现有的 `KeycloakUsernameAllocator` 从人员 ID 生成：一般是 ID 转小写；两个 ID 只差大小写时，后到的一个加 `.<36 进制>` 后缀（现场约定只差大小写的 ID 是两个账号，C91）。同名冲突按人员 ID 判断，并且在生成登录名之前完成：MDM 同步要用的登录名已被本地人员占用时（`person_source='DTS'`，或没有人员编码、也不是 MDM 人员的存量账号），不自动接管，跳过该人员并报告 `PERSON_ID_CONFLICT`，由管理员决定：确认是同一人则转为 MDM 人员；不是同一人则先把本地人员换到新的本地用户名（T09）。本地人员的用户名必须使用 MDM 不会签发的格式，并且不能与分配器的后缀格式重合（具体规则由 T01 按 MDM ID 格式确定；三员等系统账号列入固定豁免清单）。本地人员转正、MDM 下发了新 ID 时，由管理员执行“关联到 MDM 人员”，经现有审批后转移资产和授权（T09） | 用户已定（2026-10-26，选项 ①；按人员 ID 判断，2026-10-26 修订）；用户名格式由 T01 确定 | 用户答复 3、C；C91 |
| D37 | 本地编码空间：本地部门与“未分配”等虚拟节点的编码都使用前缀 `DTS-`。新建本地部门时默认按 `DTS-` 加序号自动生成（例如 `DTS-000123`），也可以手工填写前缀之后的部分。MDM 下发的编码若带该前缀则拒收 | 用户已确认前缀不冲突（2026-10-26）；T01 记录集团编码格式依据 | 用户答复 5 |
| D38 | MDM 编码按原值保存和输出（去除首尾空白）；比较不区分大小写；仅大小写不同的两个编码视为冲突，禁止并存；编码长度不超过 64（下游多数部门列为 `varchar(64)`，C91），超长的拒收；所有编码不可修改、不可复用；MDM 停用的组织保留编码，状态置为停用 | 建议，T01 确认 | C79；C91；C6 |
| D39 | 审计与日志类表保留原始值，不改写；展示时通过迁移台账把 ID 换算为编码 | 建议，T01 确认 | 审计不可改写 |
| D40 | 升级完成前强制全部用户重新登录，让所有令牌都带编码；之后入口不再接受 ID | 建议，T01 确认 | D34；不留兼容 |

## 3. 现状与影响面

现状证据见账本 C75–C85、C89–C91：

- Keycloak `dept_code` 有两条写入路径：MDM 同步写编码，DTS 页面编辑写节点 ID（C75），v2.2.1 起各版本都是如此（C76）。
- 手工建的组织和“未分配”节点没有编码（C77）；MDM 同步不会处理这类节点，也不处理 MDM 已删除的组织（C78）。
- 平台判断资产归属时做字符串精确比较，结果是部门对自己的资产时有时无；另有四处“编码或 ID 都认”的兼容代码（C81）。
- MDM 人员同步时，先由 `KeycloakUsernameAllocator` 从人员 ID 生成登录名，再按登录名匹配 Keycloak 用户（C89、C91）。分配器把“没有人员编码的占用账号”当作可以直接认领，这正是 D43 要禁止的自动接管。MDM 新建的账号先禁用，由管理员在 DTS 中启用；MDM 状态只同步到 `mdm_enabled`（C90）。
- 按用户存放的归属与授权列：admin 约 8 张表、platform 约 28 张、analytics 约 12 张（C90，T01 用实际库表复核），是 T09 转移的对象；创建人、修改人等历史列不转移。
- platform 只按本地会话表 `portal_sessions` 校验令牌，会话 30 分钟滑动续期；停用 Keycloak 账号不会让已登录的会话立即失效（C91）。
- 下游部门列的长度不一致：`organization_node.dept_code` 为 128，platform 与 analytics 中多数部门列为 64（C91）。`asset_grant` 有唯一约束 `uq_asset_grant_asset_grantee_perm`，换算或转移后可能与已有行重复（C91）。

持久化部门值（Liquibase 扫描，T01 用实际库表复核）：

| 服务 / 库 | 要迁移 | 不迁移（D39 或非部门值） |
|---|---|---|
| Keycloak | 用户属性 `dept_code`；组属性新增 `dept_code` | — |
| dts-admin（库 `PG_DB_DTADMIN`） | `organization_node.dept_code` 补齐：现有无编码的手工节点，按人工处理清单并入 MDM 节点、保留为本地部门（须位于本所根之下，必要时一并调整上级）或改为保留节点；`admin_keycloak_user.dept_code`；`admin_workflow_step.dept_binding`（T01 确认取值格式） | `scope_org_id`、`owner_org_id`（内部外键）；`person_profile`、`person_import_record`（来源原始数据） |
| dts-platform（库 `PG_DB_DTPS`） | `asset_ownership.owner_dept_code`；`asset_grant.grantee_id`、`catalog_dataset_grant.grantee_id/grantee_dept`（仅部门类型）；`bi_report_link.dept_codes`（列表）；`svc_token.subject_dept_code`；`catalog_dataset_access_request.owner_dept/requester_dept/target_dept`；`catalog_dataset_access_task.dept_code`；`catalog_lifecycle_request.owner_dept`；`catalog_lifecycle_control_action.requester_dept`；其余 26 张表的 `owner_dept` 列（catalog、gov、infra、modeling、semantic、std、dev、query 各域，清单见 T05）；合计 35 张表 | `catalog_metadata_change_log.actor_dept`、`bi_report_visit.dept_code`、`infra_external_run_log.owner_dept`（日志）；`portal_sessions.dept_code`（会话，D40 清空）；`infra_project_cockpit_row.dept`（PJM 业务部门名称，归 F3/T04）；`catalog_dataset_security_mapping.dept_field`（存的是字段名） |
| dts-analytics（库 `PG_DB_ANALYTICS`） | `analytics_screen.owner_dept_code`、`analytics_screen_template.owner_dept`、`analytics_public_link.dept`、`analytics_screen_access.grantee_id`（部门类型） | `analytics_query_trace.dept`、`analytics_explore_session.dept`（日志） |
| dts-ingestion（compose 中与 platform 同用 `PG_DB_DTPS`，T01 按运行配置核对） | `ingestion_task.owner_dept` | — |

库名均以目标环境运行中服务的生效配置为准，仓库中的默认值（`dts_admin` 等）不作依据，读取方式见 T01 第 0 步。

## 4. 接口与数据约定

| 类型 | 对象 | 关键字段 / 规则 |
|---|---|---|
| 编码 | `deptCode` | ASCII；长度 ≤ 64（下游多数部门列为 `varchar(64)`；`organization_node.dept_code` 列宽仍为 128）；比较不区分大小写；不可修改、不可复用（D38）。MDM 编码按原值保存，字符集由 T01 按 MDM 样本确定；本地编码必须以 `DTS-` 开头（D37），MDM 编码不得以该前缀开头 |
| admin 表 | `organization_node` | 新增 `master_source varchar(16) not null`，取值 `MDM` / `DTS` / `RESERVED`。迁移完成后（T06 收紧步骤）`dept_code` 设为 `NOT NULL`，并建唯一索引 `uk_org_node_dept_code_ci` on `upper(dept_code)`，替换区分大小写的 `uk_org_node_dept_code`；在此之前，不区分大小写的唯一性由应用在新建和同步时检查。索引不在升级的第一步建，因为存量中仅大小写不同的编码要先经人工处理 |
| admin 开关 | 迁移窗口 | admin 库中的一条状态记录，由 T06 的升级流程打开和关闭。打开期间：MDM 回调照常接收并保存文件，但不导入，关闭后按接收顺序补导；组织的新建、修改、删除和人员部门修改返回 409 `MIGRATION_IN_PROGRESS` |
| admin API | `POST /api/admin/orgs` | 新建本地部门。请求体 `{name, parentId, description, deptCode?}`：`deptCode` 省略时自动生成本地编码；填写时须带 `DTS-` 前缀且合法，否则 422 `DEPT_CODE_INVALID` 或 422 `DEPT_CODE_NAMESPACE`；重复（不区分大小写）→ 409 `DEPT_CODE_DUPLICATE`；上级必须是本所根或本所根下的本地部门，否则 409 `ORG_PARENT_NOT_ALLOWED`；新节点 `master_source='DTS'` |
| admin API | `PUT /api/admin/orgs/{id}` | 修改编码 → 409 `DEPT_CODE_IMMUTABLE`；对 MDM 节点修改名称或上级 → 409 `ORG_MANAGED_BY_MDM`；本地节点可改名称和上级，新上级同样须满足 D35，否则 409 `ORG_PARENT_NOT_ALLOWED`；本地属性对所有节点可改 |
| admin API | `DELETE /api/admin/orgs/{id}` | 只允许删除本地节点，且沿用现有删除保护（下属人员、子节点、授权）；MDM 节点 → 409 `ORG_MANAGED_BY_MDM`；保留节点 → 409 `ORG_RESERVED` |
| admin → 其他服务 | `GET /api/admin/platform/orgs` | 节点 `{deptCode, name, parentCode, status, masterSource, id}`；下游只用 `deptCode` 作键，`id` 仅供展示排序。这份结构作为后续主数据服务的组织数据约定（R43） |
| admin 表 | `admin_keycloak_user` | 新增 `person_source varchar(8) not null`（`MDM` / `DTS`）；新增 `linked_to_username varchar(64)`（与 `username` 同长），记录关联或换名后的去向（T09）。已有列 `person_code varchar(64)` 保存 MDM 人员 ID（区分大小写，D43）；存量 MDM 账号缺少人员编码的，由 T05 补齐。人员来源和人员编码都按 T05 回填，回填结果经预览核对后执行 |
| admin 用户 | 用户新建 / 更新 / 审批 | 写入 Keycloak `dept_code` 的值只能是启用组织的 `deptCode`；组织无编码 → 422 `ORG_CODE_REQUIRED`；目标组织已停用 → 409 `ORG_DISABLED`；部门当前由 MDM 维护时修改部门 → 409 `PERSON_DEPT_MANAGED_BY_MDM`；新建本地人员的用户名不符合本地格式 → 422 `USERNAME_NAMESPACE` |
| admin 人员 | 部门维护权（D36） | `person_source='MDM'` 且 `mdm_enabled=1`：MDM 维护；`person_source='MDM'` 且 `mdm_enabled=0`：DTS 维护，同步时不覆盖 `dept_code`；MDM 重新启用时收回，记审计 `PERSON_DEPT_RECLAIMED_BY_MDM`（原部门、新部门）；`person_source='DTS'`：DTS 维护 |
| admin 人员 | 同名冲突（D43） | 判断在 `KeycloakUsernameAllocator` 生成登录名之前完成，以人员 ID（`person_code`，区分大小写）为准：已有账号的人员编码与本次 ID 相同 → 同一人，沿用其登录名；登录名被占用，占用者是 MDM 人员且人员编码不同（只差大小写）→ 沿用现有后缀规则；占用者是本地人员（`person_source='DTS'`），或没有人员编码、也不是 MDM 人员 → 冲突：跳过该人员，记 `PERSON_ID_CONFLICT`，在用户页列出。分配器中“没有人员编码就直接认领”的分支删除。管理员处理：`CONFIRM_SAME`（转为 MDM 人员，写入人员编码，部门改为 MDM 值，审计 `PERSON_CONFIRMED_AS_MDM`）或 `REASSIGN_LOCAL`（经 T09 把本地人员换到新的本地用户名，原登录名腾出后由下一次 MDM 同步建立） |
| admin API | `POST /api/admin/users/{username}/link-requests` | 本地人员关联到 MDM 人员或换名（T09）。请求体 `{mode: LINK_TO_MDM \| RENAME_LOCAL, targetUsername}`；服务端生成转移清单，连同各服务清单的摘要一起写入现有审批单；目标不是 MDM 人员（LINK）或不符合本地格式（RENAME）→ 422；源不是本地人员 → 409 `PERSON_NOT_LOCAL`；源或目标已有进行中的请求 → 409 `LINK_IN_PROGRESS`。执行前重新生成清单，摘要与审批时不同 → 请求退回“待重新审批”，不执行 |
| 审计 | 新增审计动作 | `DEPT_CODE_UNRESOLVED`、`PERSON_ID_CONFLICT`、`PERSON_CONFIRMED_AS_MDM`、`PERSON_DEPT_RECLAIMED_BY_MDM`、`PERSON_LINKED_TO_MDM`、`PERSON_RENAMED_LOCAL`，以及组织新建、修改、删除，迁移窗口的打开与关闭，迁移批次的执行与回滚，关联请求的冻结、执行、退回与回滚，均按 D2 在 dts-admin 审计资源字典中登记（changelog），不得落入“未分类” |
| Keycloak | 用户属性与组属性 | 用户 `dept_code` = 有效编码或不设置；组属性新增 `dept_code`；协议映射 `dept_code` 不变 |
| 登录入口 | forward-auth 输出 `X-DTS-Dept-Code` | 只输出组织目录中存在且启用的编码（MDM 或本地）；其他情况不输出该头，并记审计 `DEPT_CODE_UNRESOLVED`；`PlatformContext` 只读该头（依赖 FR01） |
| 写入校验 | platform / analytics / ingestion | 客户端提交的部门值必须是目录中的有效编码，否则 422 `DEPT_CODE_UNKNOWN`；服务端从登录上下文取到的值直接使用 |
| 迁移 API | 每个服务 `POST /api/internal/dept-code-migrations/preview` | 返回 `{previewHash, counts{CONVERT,KEEP,COLLISION,UNKNOWN,DEDUP}, items[{table,column,rowKey,oldValue,proposedValue,decision}], truncated}`；`previewHash` 覆盖组织目录和本次涉及的行 |
| 迁移 API | `POST /api/internal/dept-code-migrations/apply` | 请求 `{previewHash, resolutions[{table,column,rowKey,targetDeptCode}]}`；预览已过期 → 409 `PREVIEW_STALE`；仍有未处理的 COLLISION/UNKNOWN → 409 `UNRESOLVED_REMAINING`；返回 `{batchId, status, applied, skipped, failed}` |
| 迁移 API | `POST /api/internal/dept-code-migrations/{batchId}/retry`、`/rollback` | retry 只重做 `FAILED` 的项；rollback 可用于 `APPLIED` 与 `PARTIALLY_APPLIED` 批次；当前值已不等于台账中的新值 → 该项跳过并报告；DEDUP 删除的行按台账中保存的整行恢复 |
| 迁移表 | `{svc}_dept_code_migration_batch` 与 `{svc}_dept_code_migration_item`，`svc` 取 `admin` / `platform` / `analytics` / `ingestion`（platform 与 ingestion 默认同库，表名必须按服务区分） | batch：`id uuid pk, kind(DEPT_CODE/USER_REF), preview_hash, status, created_by, created_at, applied_at, rolled_back_at`，`status` 取 `PREVIEWED` / `APPLYING` / `APPLIED` / `PARTIALLY_APPLIED` / `FAILED` / `ROLLING_BACK` / `ROLLED_BACK`；item：`batch_id fk, table_name, column_name, row_key, old_value, new_value, decision, status(PENDING/APPLIED/SKIPPED/FAILED), error, deleted_row jsonb`，唯一键 `(batch_id, table_name, column_name, row_key)`。T09 的用户引用转移用同一套表，`kind='USER_REF'` |
| 人工处理清单 | `dept-code-resolutions.csv` | 列 `kind(ORG/VALUE/PERSON), source, action, target, target_parent_code, decided_by, note`。`ORG`：`MERGE`（人员和授权并入某个 MDM 节点）、`KEEP_LOCAL`（保留为本地部门，`target` 可留空自动生成；当前上级是 MDM 节点时必须给 `target_parent_code`，即本所根或本所根下的本地部门）、`RESERVED`；MERGE 节点下的本地子部门各自另占一行，选 KEEP_LOCAL（给出合法的新上级）或 MERGE，不随父节点并入 MDM 部门；`VALUE` + `MAP`：ID 与编码重合的值和未知值；`PERSON`：存量人员来源、人员编码回填与同名冲突（`MDM` / `DTS` / `CONFIRM_SAME` / `REASSIGN_LOCAL`）。由 T06 的升级流程读入 |

换算规则（T05），按以下顺序判断，命中即停：

1. 该行该列在台账中有已执行的记录（含人工处理后保持原值的记录），且当前值等于记录中的新值 → KEEP；
2. 同时等于某个组织 ID 和另一个组织的编码 → COLLISION（例如某个组织的编码是 `"90"`，同时另一个组织的节点 ID 是 90）；
3. 值是有效编码 → KEEP；
4. 纯数字、等于某个组织 ID、该组织有编码 → CONVERT；
5. 其他 → UNKNOWN。

CONVERT 和人工处理后要改写的行，如果改写后与同表已有行在唯一约束上重复（如 `uq_asset_grant_asset_grantee_perm`），改判为 DEDUP：保留已有行，删除换算行，整行存入台账 `deleted_row` 以便回滚。

COLLISION 和 UNKNOWN 必须经人工处理后才能执行 apply。迁移完成后的复检只看“每个值都是目录中的有效编码”（UNKNOWN 为 0）：换算完成后 ID 不再出现，数字编码与某个节点 ID 相同不再构成问题，复检不按 COLLISION 计数。

## 5. UI/UX 规格

不新增菜单。

| 页面 | 变化 | 四态 |
|---|---|---|
| admin 组织机构 `/admin/orgs`（`org-management.tsx`） | 列表增加“部门编码”“来源（MDM / 本地 / 系统保留）”两列；“新建部门”在本所根和本地部门上可用，在 MDM 部门上不可用（提示“本地部门只能建在本所根之下”）；编码默认自动生成，也可手工填写前缀之后的部分；MDM 节点的改名、移动、删除按钮置灰，提示“由 MDM 维护”；本地节点可改名、在本所根之下移动、删除（受删除保护）；所有节点的编码只读；保留节点显示“系统保留”标签，不可删除 | 空：引导“请先完成 MDM 组织同步”；错误：就地显示接口返回原因 |
| admin 用户管理（`user-management.tsx`、`user-management.modal.tsx`、`user-detail.tsx`） | 部门显示“名称（编码）”，人员带来源标签（MDM / 本地）；MDM 人员在 MDM 启用时部门只读，提示“部门由 MDM 维护”，MDM 停用且 DTS 启用（返聘）时部门可编辑，提示“MDM 已停用，部门由 DTS 维护”；新建本地人员时校验用户名格式；本地人员详情页提供“关联到 MDM 人员 / 更换本地用户名”操作（T09），提交后进入现有审批；列表顶部显示待处理的同名冲突，逐条选择“确认是同一人 / 更换本地用户名” | 选到无编码或停用组织时显示对应原因；审批中显示“关联待审批” |
| platform 部门下拉（`DeptSelect`、资产归属页等） | 选项的值为编码，本地部门同样列出；遇到未识别的旧值显示“未识别部门值”，迁移完成后应不再出现 | 提交未知值时显示 422 原因 |
| 升级报告 `om.html` | 新增“部门编码迁移”一节：各服务 CONVERT/KEEP/COLLISION/UNKNOWN/DEDUP 计数、无编码手工节点清单（待选 MERGE / KEEP_LOCAL / RESERVED，及所需的新上级；MERGE 节点下的本地子部门单独列出）、人员来源与人员编码回填清单、同名冲突清单、待处理值清单、人工处理清单模板路径、迁移窗口状态、门禁结果 | 门禁未过时显示阻断原因；迁移窗口打开期间提示“组织与人员部门暂停修改，MDM 推送暂缓导入”；提示用户全部需要重新登录 |

操作走查：

- **现场升级**：执行升级预检 → 查看报告中的待处理清单 → 业务填写 `dept-code-resolutions.csv` → 再次预检确认门禁通过 → 打开迁移窗口 → 执行 admin 迁移 → 重新预览并执行 platform、analytics、ingestion 迁移 → 强制重新登录 → 收紧约束 → 关闭迁移窗口并补导期间收到的 MDM 推送 → 抽查 admin 组织页、用户管理和 platform 资产归属页。
- **日常**：在本所根下新建本地部门，再在其下新建一层本地部门 → 新建一名实习生（本地用户名）并选择该部门 → 实习生登录，在 platform 中新建资产，其归属部门为该本地编码。
- **转正**：MDM 推送该实习生的新 ID → 管理员在实习生详情页选“关联到 MDM 人员”，查看转移清单 → 审批通过 → 实习生账号被立即登出并停用 → 资产与授权转到 MDM 账号 → 原本地账号显示“已关联到 …”；MDM 账号的部门仍按 MDM 维护，证书需按现有流程重新绑定。

浏览器兼容 Chrome 95，现场用麒麟浏览器打开 `om.html`。

## 6. Task

| Task | 产出 | 依赖 | 估算（人日） | 状态 |
|---|---|---|---|---|
| [T01](T01-现场部门数据画像与规则确定.md) | 只读画像、D38–D40 确认、MDM 编码与 ID 格式及长度、本地用户名规则、存量本地账号与人员编码核对、人员来源回填规则、实际库表与用户引用列清单 | 授权的只读访问 | 2–3 | READY |
| [T02](T02-组织编码与维护权.md) | admin 组织：按来源区分维护权、本地部门层级规则与本地编码、MDM 前缀拦截与一致性校验（未出现的组织只报告）、停用处理、保留节点、组属性、迁移窗口开关、组织页 | T01 | 5–7 | DRAFT |
| [T03](T03-人员部门与Keycloak属性只写编码.md) | admin 用户与 Keycloak 只写编码；人员来源标记；部门维护权随 MDM 状态切换；按人员 ID 判断同名冲突并改造用户名分配器；本地用户名格式；删除按 ID 回显的旧逻辑 | T01、T02 | 4.5–6 | DRAFT |
| [T04](T04-登录入口与全部写入口只认编码.md) | forward-auth 校验、`PlatformContext`、删除四处“编码或 ID 都认”的兼容代码、客户端部门值校验 | T01、T02；FR01 | 5–7 | DRAFT |
| [T05](T05-存量部门值迁移与人工处理.md) | 四个服务与 Keycloak 的迁移（预览、执行、重试、回滚）、无编码手工节点处理、人员来源与人员编码回填、重复行处理、台账 | T01、T02 | 9–12.5 | DRAFT |
| [T06](T06-升级顺序门禁与回退.md) | 升级顺序、迁移窗口、预检报告、门禁、强制重新登录、收紧约束与建唯一索引、回退演练 | T02–T05、T09 | 3.5–5 | DRAFT |
| [T07](T07-测试设计与混合数据样本.md) | F4-TC01–F4-TC22 与混合数据样本 | 本文档 | 2–3 | READY |
| [T08](T08-集成页面与升级演练验收.md) | 运行实例集成、页面验收、84.99 备份副本升级演练与回退 | T02–T07、T09 | 3–4 | DRAFT |
| [T09](T09-本地人员关联与用户引用转移.md) | “关联到 MDM 人员 / 更换本地用户名”：审批与清单摘要、冻结与登出、按归属分类转移、腾出原用户名、预览、执行、回滚 | T01、T03、T05 | 5.5–8 | DRAFT |

合计 39.5–55.5 人日，不含业务方人工处理和现场窗口的等待时间。READY 的只有 T01（只读画像，执行需要用户授权访问）和 T07（测试设计）。其余 Task 依赖 T01 确定的编码与用户名格式、D38–D40 和实际库表清单。

顺序：FR01 修复 → T01 + T07 → T02 → T03、T04、T05 并行 → T09 → T06 → T08。F3 的 T02 及之后的编码工作以本 Feature 的接口约定和写入校验为准，在 T04 完成前不得开始。

## 7. Definition of Ready（Feature 级）

- [x] 目标可验收：§1 与 R36–R44
- [x] 接口与数据约定已写出：§4（编码字符集、本地用户名格式待 T01 确定）
- [x] 端到端流程已理清：MDM / DTS 本地维护 → admin 组织与人员 → Keycloak → forward-auth → platform / analytics / ingestion 读写 → 迁移与用户引用转移 → 升级报告
- [x] UI 位置已明确：§5
- [x] 维护权决策：D35、D36、D37、D41、D42、D43 已由用户确定
- [ ] 其余决策：D38–D40 待 T01
- [ ] 现场画像：T01 未执行

## 8. 完成标准

- R36–R44 对应用例（[F4 测试方案](../../it/f4-test-plan.md)）在同一正式包上通过；
- 迁移后，所有非日志表中的部门值都是有效编码（复检 UNKNOWN 为 0）；同名冲突与人员来源均已处理；
- 全仓检索不到“编码或 ID 都认”的匹配逻辑（检索方式见 T04）；
- 84.99 备份副本完成升级演练和按批次回退；
- 源码与测试、正式交付包、容器部署、页面验收四类结果分别记录。

## 9. 非目标

- 对外发布主数据服务 API：后续 Feature，本期只确定组织数据约定（R43）；
- 人员主数据的对外约定：本期只保证人员部门值、来源和身份关联正确，人员字段的对外发布随后续主数据服务设计；
- PJM 业务部门名称与编码的对应关系：归 F3/T04；
- 部门树继承授权、跨部门授权：F3 候选；
- 更换 Keycloak 登录流程或协议映射名称。
