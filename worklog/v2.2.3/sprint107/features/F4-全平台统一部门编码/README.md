# F4：全平台统一部门编码

产品能力：DTS-DEPARTMENT-CODE-UNIFICATION；版本：v2.2.3；规划日期：2026-10-26。
状态：**DRAFT**；优先级：P0（F3 部门数据范围的前置条件）；负责人与排期待指派。
基线：本地同步副本 v2.2.3 `cfb56540b`；源码事实见 sprint README 账本 C75–C89。
来源：[F3 草稿复核](../../it/20261025-f3-draft-review.md) FR06 / §4.1，以及用户决定 D-F3-01、D-F3-02（2026-10-25）和 D33、D35、D36、D41（2026-10-26）。

## 1. 目标

admin、platform、Keycloak、analytics、ingestion 中**所有部门引用都使用唯一、稳定的 `deptCode`**。编码有两个来源：MDM 下发的组织用 MDM 编码；研究所在 DTS 中补充的本地部门用 DTS 本地编码，两者分属互不重叠的编码空间。具体目标：

- 同一用户的部门值不再在编码和组织节点 ID 之间来回变化；
- v2.2.1 起各版本遗留的 ID 值全部换算为编码，换算可预览、可按批次回滚；
- 发布后不保留任何“编码或 ID 都认”的兼容逻辑；
- 研究所级组织主数据（MDM 中本所子树加上 DTS 本地补充）的契约冻结到可以对外发布的程度，供 DTS 后续在所内为其他应用提供主数据服务。

完成标准是“不留缺陷”：不把兼容代码清理、存量裁决或部分表迁移推到后续版本。

## 2. 决策

| ID | 决策 | 状态 | 依据 |
|---|---|---|---|
| D33 | 现场必须接入 MDM；DTS 后续在所内为其他应用提供主数据服务 | 用户已定（2026-10-26） | 用户指示 |
| D34 | 部门唯一键为 `deptCode`（即 D-F3-02）。组织节点 ID 只作 dts-admin 内部外键（`scope_org_id`、`owner_org_id`、父子关系），不出现在 Keycloak、令牌、请求头、其他服务的库表或对外接口中 | 用户已定（2026-10-25） | D-F3-02 |
| D41 | MDM 的范围是整个集团 / 公司 / 研究院；DTS 的范围是研究所（二级单位）。DTS 管理并对外提供的组织主数据，是 MDM 中本所子树加上 DTS 本地补充 | 用户已定（2026-10-26） | 用户指示 |
| D35 | 按节点来源区分维护权，不按环境整体锁定：MDM 节点的编码、名称、上级只由 MDM 同步维护，DTS 中只能改本地属性（数据密级、联系人、说明）；DTS 可以新建本地部门（不常用），本地部门的名称、上级可以在 DTS 修改，编码创建后不可修改。MDM 同步不新建、不修改、不停用本地部门 | 用户已定（2026-10-26）；细则由 T01 确认 | 用户指示 |
| D36 | 人员分为两类。MDM 人员：部门以 MDM 为准，DTS 中只读。本地人员（如实习生）：在 DTS 新建，部门可在 DTS 维护，可选任一启用的 MDM 部门或本地部门。三员、运维、服务账号属于本地人员，可以不设部门。本地人员后来出现在 MDM 中时由 MDM 接管：转为 MDM 人员，部门改为 MDM 的值，并记录审计 | 用户已定 DTS 可新建人员（2026-10-26）；接管规则与判定字段由 T01 确认 | 用户指示；C89 |
| D37 | 本地编码空间：本地部门与“未分配”等虚拟节点的编码都使用 DTS 专用前缀（建议 `DTS-`）。新建本地部门时默认按 `DTS-` 加序号自动生成（例如 `DTS-000123`），也可以手工填写前缀之后的部分。MDM 下发的编码若带该前缀则拒收；前缀须由 T01 按集团 MDM 编码格式确认不会冲突 | 建议，T01 确认 | C77；C78 |
| D38 | MDM 编码按原值保存和输出（去除首尾空白）；比较不区分大小写；仅大小写不同的两个编码视为冲突，禁止并存；所有编码不可修改、不可复用；MDM 停用的组织保留编码，状态置为停用 | 建议，T01 确认 | C79；C6 |
| D39 | 审计与日志类表保留原始值，不改写；展示时通过迁移台账把 ID 换算为编码 | 建议，T01 确认 | 审计不可改写 |
| D40 | 升级完成前强制全部用户重新登录，让所有令牌都带编码；之后入口不再接受 ID | 建议，T01 确认 | D34；不留兼容 |
| D42 | MDM 同步只纳入本所子树（以配置的本所根编码为界），子树之外的记录不入库并计入同步日志；人员同步只纳入部门在本所子树内的人员。具体取决于 MDM 实际推送的范围，由 T01 确认 | 建议，T01 确认 | D41；C78 |

## 3. 现状与影响面

现状证据见账本 C75–C85、C89：

- Keycloak `dept_code` 有两条写入路径：MDM 同步写编码，DTS 页面编辑写节点 ID（C75），v2.2.1 起各版本都是如此（C76）。
- 手工建的组织和“未分配”节点没有编码（C77）；MDM 同步不会处理这类节点，也不处理 MDM 已删除的组织（C78）。
- 平台判断资产归属时做字符串精确比较，结果是部门对自己的资产时有时无；另有四处“编码或 ID 都认”的兼容代码（C81）。
- 人员已有来源类型 `PersonSourceType`（`MDM` / `MANUAL` / `EXCEL` / `API`）；MDM 人员同步按用户名匹配 Keycloak 用户（C89）。

持久化部门值（Liquibase 扫描，T01 用实际库表复核）：

| 服务 / 库 | 要迁移 | 不迁移（D39 或非部门值） |
|---|---|---|
| Keycloak | 用户属性 `dept_code`；组属性新增 `dept_code` | — |
| dts-admin（库 `PG_DB_DTADMIN`） | `organization_node.dept_code` 补齐：现有无编码的手工节点，按裁决并入 MDM 节点、保留为本地部门并分配本地编码，或改为保留节点；`admin_keycloak_user.dept_code`；`admin_workflow_step.dept_binding`（T01 确认取值形态） | `scope_org_id`、`owner_org_id`（内部外键）；`person_profile`、`person_import_record`（来源原始数据） |
| dts-platform（库 `PG_DB_DTPS`） | `asset_ownership.owner_dept_code`；`asset_grant.grantee_id`、`catalog_dataset_grant.grantee_id/grantee_dept`（仅部门类型）；`bi_report_link.dept_codes`（列表）；`svc_token.subject_dept_code`；`catalog_dataset_access_request.owner_dept/requester_dept/target_dept`；`catalog_dataset_access_task.dept_code`；`catalog_lifecycle_request.owner_dept`；`catalog_lifecycle_control_action.requester_dept`；其余 26 张表的 `owner_dept` 列（catalog、gov、infra、modeling、semantic、std、dev、query 各域，清单见 T05）；合计 35 张表 | `catalog_metadata_change_log.actor_dept`、`bi_report_visit.dept_code`、`infra_external_run_log.owner_dept`（日志）；`portal_sessions.dept_code`（会话，D40 清空）；`infra_project_cockpit_row.dept`（PJM 业务部门名称，归 F3/T04）；`catalog_dataset_security_mapping.dept_field`（存的是字段名） |
| dts-analytics（库 `PG_DB_ANALYTICS`） | `analytics_screen.owner_dept_code`、`analytics_screen_template.owner_dept`、`analytics_public_link.dept`、`analytics_screen_access.grantee_id`（部门类型） | `analytics_query_trace.dept`、`analytics_explore_session.dept`（日志） |
| dts-ingestion（compose 中与 platform 同用 `PG_DB_DTPS`，T01 按运行配置核对） | `ingestion_task.owner_dept` | — |

库名均以目标环境运行中服务的生效配置为准，仓库中的默认值（`dts_admin` 等）不作依据，读取方式见 T01 第 0 步。

## 4. 契约定义

| 类型 | 契约 | 关键字段 / 规则 |
|---|---|---|
| 编码 | `deptCode` | ASCII；长度 ≤ 128（沿用 `varchar(128)`）；比较不区分大小写；不可修改、不可复用（D38）。MDM 编码按原值保存，字符集由 T01 按 MDM 样本冻结；本地编码必须以本地前缀开头（D37），MDM 编码不得以该前缀开头 |
| admin 表 | `organization_node` | `dept_code` 迁移完成后 `NOT NULL`；新增唯一索引 `uk_org_node_dept_code_ci` on `upper(dept_code)`，替换区分大小写的 `uk_org_node_dept_code`；新增 `master_source varchar(16) not null`，取值 `MDM` / `DTS` / `RESERVED` |
| admin API | `POST /api/admin/orgs` | 新建本地部门。请求体 `{name, parentId, description, deptCode?}`：`deptCode` 省略时自动生成本地编码；填写时须带本地前缀且合法，否则 422 `DEPT_CODE_INVALID` 或 422 `DEPT_CODE_NAMESPACE`；重复（不区分大小写）→ 409 `DEPT_CODE_DUPLICATE`；上级可以是 MDM 节点或本地节点，上级已停用 → 409 `ORG_PARENT_DISABLED`；新节点 `master_source='DTS'` |
| admin API | `PUT /api/admin/orgs/{id}` | 修改编码 → 409 `DEPT_CODE_IMMUTABLE`；对 MDM 节点修改名称或上级 → 409 `ORG_MANAGED_BY_MDM`；本地节点可改名称和上级；本地属性对所有节点可改 |
| admin API | `DELETE /api/admin/orgs/{id}` | 只允许删除本地节点，且沿用现有删除保护（下属人员、子节点、授权）；MDM 节点 → 409 `ORG_MANAGED_BY_MDM`；保留节点 → 409 `ORG_RESERVED` |
| admin → 其他服务 | `GET /api/admin/platform/orgs` | 节点 `{deptCode, name, parentCode, status, masterSource, id}`；只含本所子树与本地节点（D41/D42）；下游只用 `deptCode` 作键，`id` 仅供展示排序。这份结构作为后续主数据服务的组织契约（R43） |
| admin 用户 | 用户新建 / 更新 / 审批 | 写入 Keycloak `dept_code` 的值只能是启用组织的 `deptCode`（MDM 部门或本地部门）；组织无编码 → 422 `ORG_CODE_REQUIRED`；修改 MDM 人员的部门 → 409 `PERSON_DEPT_MANAGED_BY_MDM`；本地人员可新建和修改部门 |
| admin 人员 | MDM 接管 | MDM 同步遇到同用户名的本地人员时，转为 MDM 人员，部门改为 MDM 值，记录审计 `PERSON_TAKEN_OVER_BY_MDM`（含原部门与新部门）；判定字段由 T01 确认 |
| Keycloak | 用户属性与组属性 | 用户 `dept_code` = 有效编码或不设置；组属性新增 `dept_code`；协议映射 `dept_code` 不变 |
| 登录入口 | forward-auth 输出 `X-DTS-Dept-Code` | 只输出组织目录中存在且启用的编码（MDM 或本地）；其他情况不输出该头，并记审计 `DEPT_CODE_UNRESOLVED`；`PlatformContext` 只读该头（依赖 FR01） |
| 写入校验 | platform / analytics / ingestion | 客户端提交的部门值必须是目录中的有效编码，否则 422 `DEPT_CODE_UNKNOWN`；服务端从登录上下文取到的值直接使用 |
| 迁移 API | 每个服务 `POST /api/internal/dept-code-migrations/preview` | 返回 `{previewHash, counts{CONVERT,KEEP,COLLISION,UNKNOWN}, items[{table,column,rowKey,oldValue,proposedValue,decision}], truncated}` |
| 迁移 API | `POST /api/internal/dept-code-migrations/apply` | 请求 `{previewHash, resolutions[{table,column,rowKey,targetDeptCode}]}`；预览已过期 → 409 `PREVIEW_STALE`；仍有未裁决的 COLLISION/UNKNOWN → 409 `UNRESOLVED_REMAINING`；返回 `{batchId, applied, skipped}` |
| 迁移 API | `POST /api/internal/dept-code-migrations/{batchId}/rollback` | 只能回滚 `APPLIED` 批次；当前值已不等于台账中的新值 → 该项跳过并报告 |
| 迁移表 | `{svc}_dept_code_migration_batch` 与 `{svc}_dept_code_migration_item`，`svc` 取 `admin` / `platform` / `analytics` / `ingestion`（platform 与 ingestion 默认同库，表名必须按服务区分） | batch：`id uuid pk, preview_hash, status(PREVIEWED/APPLIED/ROLLED_BACK), created_by, created_at, applied_at, rolled_back_at`；item：`batch_id fk, table_name, column_name, row_key, old_value, new_value, decision`，唯一键 `(batch_id, table_name, column_name, row_key)` |
| 裁决文件 | `dept-code-resolutions.csv` | 列 `kind(ORG/VALUE), source, action(MERGE/KEEP_LOCAL/RESERVED/MAP), target_dept_code, decided_by, note`。现有无编码手工节点用 `ORG`：MERGE 并入指定 MDM 节点，KEEP_LOCAL 保留为本地部门（目标编码可留空，自动生成），RESERVED 改为保留节点；撞值和未知值用 `VALUE` + `MAP`。由 T06 的升级流程读入 |

换算规则（T05）：值已是有效编码 → KEEP；纯数字、等于某个组织 ID、该组织有编码、且不等于任何现有编码 → CONVERT；同时等于某个组织 ID 和另一个组织的编码 → COLLISION（例如某个组织的编码是 `"90"`，同时另一个组织的节点 ID 是 90）；其他 → UNKNOWN。COLLISION 和 UNKNOWN 必须裁决后才能执行 apply。

## 5. UI/UX 规格

不新增菜单。

| 页面 | 变化 | 四态 |
|---|---|---|
| admin 组织机构 `/admin/orgs`（`org-management.tsx`） | 列表增加“部门编码”“来源（MDM / 本地 / 系统保留）”两列；“新建部门”始终可用，新建的是本地部门，编码默认自动生成，也可手工填写前缀之后的部分；MDM 节点的改名、移动、删除按钮置灰，提示“由 MDM 维护”；本地节点可改名、移动、删除（受删除保护）；所有节点的编码只读；保留节点显示“系统保留”标签，不可删除；停用的 MDM 节点灰显，下有本地子部门时提示“上级已停用，请调整” | 空：引导“请先完成 MDM 组织同步”；错误：就地显示接口返回原因 |
| admin 用户弹窗（`user-management.modal.tsx`） | 部门显示“名称（编码）”；MDM 人员的部门只读，提示“部门由 MDM 维护”；新建或编辑本地人员时，部门下拉列出所有启用的 MDM 部门和本地部门，以来源标签区分；三员等账号可以不选部门 | 选到无编码组织时显示 `ORG_CODE_REQUIRED` |
| platform 部门下拉（`DeptSelect`、资产归属页等） | 选项的值为编码，本地部门同样列出；遇到未识别的旧值显示“未识别部门值”，迁移完成后应不再出现 | 提交未知值时显示 422 原因 |
| 升级报告 `om.html` | 新增“部门编码迁移”一节：各服务 CONVERT/KEEP/COLLISION/UNKNOWN 计数、无编码手工节点清单（待选 MERGE / KEEP_LOCAL / RESERVED）、待裁决值清单、裁决文件模板路径、门禁结果 | 门禁未过时显示阻断原因，并提示用户全部需要重新登录 |

操作走查：

- 现场升级：执行升级预检 → 查看报告中的待裁决清单 → 业务填写 `dept-code-resolutions.csv` → 再次预检确认门禁通过 → 执行迁移 → 强制重新登录 → 抽查 admin 组织页、用户弹窗和 platform 资产归属页。
- 日常：在组织页某个 MDM 部门下新建本地部门 → 在用户管理中新建一名实习生并选择该本地部门 → 用实习生账号登录 → 在 platform 中新建资产，其归属部门为该本地编码。

浏览器兼容 Chrome 95，现场用麒麟浏览器打开 `om.html`。

## 6. Task

| Task | 产出 | 依赖 | 估算（人日） | 状态 |
|---|---|---|---|---|
| [T01](T01-现场部门数据画像与口径冻结.md) | 只读画像、D37–D40 与 D42 确认、D35/D36 细则、MDM 编码格式与推送范围、实际库表清单 | 授权的只读访问 | 1.5–2.5 | READY |
| [T02](T02-组织编码与维护权.md) | admin 组织：按来源区分维护权、本地部门与本地编码、MDM 同步范围与前缀拦截、停用处理、保留节点、组属性、唯一索引、组织页 | T01 | 4.5–6.5 | DRAFT |
| [T03](T03-人员部门与Keycloak属性只写编码.md) | admin 用户与 Keycloak 只写编码、MDM 人员部门只读、本地人员维护、MDM 接管、删除按 ID 的兜底 | T01、T02 | 3.5–5 | DRAFT |
| [T04](T04-登录入口与全部写入口只认编码.md) | forward-auth 校验、`PlatformContext`、删除四处双口径兼容、客户端部门值校验 | T01、T02；FR01 | 5–7 | DRAFT |
| [T05](T05-存量部门值迁移与人工裁决.md) | 四个服务与 Keycloak 的迁移（预览、执行、回滚）、无编码手工节点处理、台账 | T01、T02 | 8–11 | DRAFT |
| [T06](T06-升级顺序门禁与回退.md) | 升级顺序、预检报告、门禁、强制重新登录、收紧约束、回退演练 | T02–T05 | 3–4 | DRAFT |
| [T07](T07-测试设计与混合数据样本.md) | F4-TC01–F4-TC20 与混合数据样本 | 本文档 | 2–3 | READY |
| [T08](T08-集成页面与升级演练验收.md) | 运行实例集成、页面验收、84.99 备份副本升级演练与回退 | T02–T07 | 3–4 | DRAFT |

合计 30.5–43 人日，不含业务裁决和现场窗口的等待时间。READY 的只有 T01（只读画像，执行需要用户授权访问）和 T07（测试设计）。其余 Task 依赖 T01 冻结的决策细则、MDM 编码格式和推送范围。

顺序：FR01 修复 → T01 + T07 → T02 → T03、T04、T05 并行 → T06 → T08。F3 的 T02 及之后的编码工作消费本 Feature 的契约，在 T04 完成前不得开始。

## 7. Definition of Ready（Feature 级）

- [x] 目标可验收：§1 与 R36–R43
- [x] 契约已写出：§4（编码字符集、本地前缀待 T01 冻结）
- [x] 竖切片已画通：MDM / DTS 本地维护 → admin 组织与人员 → Keycloak → forward-auth → platform / analytics / ingestion 读写 → 迁移 → 升级报告
- [x] UI 落点已命名：§5
- [ ] 决策确认：D37–D40、D42 及 D35/D36 细则待 T01
- [ ] 现场画像：T01 未执行

## 8. 完成标准

- R36–R43 对应用例（[F4 测试方案](../../it/f4-test-plan.md)）在同一正式包上通过；
- 迁移后，所有非日志表中的部门值都是有效编码，COLLISION 与 UNKNOWN 均为 0；
- 全仓检索不到“编码或 ID 都认”的匹配逻辑（检索方式见 T04）；
- 84.99 备份副本完成升级演练和按批次回退；
- 源码与测试、正式交付包、容器部署、页面验收四类结果分别记录。

## 9. 非目标

- 对外发布主数据服务 API：后续 Feature，本期只冻结组织契约（R43）；
- 人员主数据的对外契约：本期只保证人员部门值正确，人员字段的对外发布随后续主数据服务设计；
- PJM 业务部门名称与编码的对应关系：归 F3/T04；
- 部门树继承授权、跨部门授权：F3 候选；
- 更换 Keycloak 登录流程或协议映射名称。
