# F4：全平台统一部门编码

产品能力：DTS-DEPARTMENT-CODE-UNIFICATION；版本：v2.2.3；规划日期：2026-10-26。
状态：**DRAFT**；优先级：P0（F3 部门数据范围的前置条件）；负责人与排期待指派。
基线：本地同步副本 v2.2.3 `cfb56540b`；源码事实见 sprint README 账本 C75–C92（引用的源码文件在 `068792092` 上未变）。
来源：[F3 草稿复核](../../it/20261025-f3-draft-review.md) FR06 / §4.1，以及用户决定 D-F3-01、D-F3-02（2026-10-25）和 D33–D45（2026-10-26）。2026-10-26 按用户要求精简：去掉本地人员关联转移、本地用户名规则和通用迁移框架，存量迁移改用升级脚本加备份表（D44）。

## 1. 目标

admin、platform、Keycloak、analytics、ingestion 中**所有部门引用都使用唯一、稳定的 `deptCode`**。MDM 下发的本所组织用 MDM 编码；研究所在 DTS 中补充的本地部门用 `DTS-` 开头的本地编码。具体目标：

- 同一用户的部门值不再在编码和组织节点 ID 之间来回变化；
- v2.2.1 起各版本遗留的 ID 值全部换算为编码，换算前有报告，换算可整体回滚；
- 发布后不保留任何“编码或 ID 都认”的兼容代码；
- MDM 同步不会自动接管同名的本地账号；
- 组织目录的字段和规则写成文档，供 DTS 后续在所内对外提供主数据服务。

## 2. 决策

| ID | 决策 | 状态 | 依据 |
|---|---|---|---|
| D33 | 现场必须接入 MDM；DTS 后续在所内为其他应用提供主数据服务 | 用户已定（2026-10-26） | 用户指示 |
| D34 | 部门唯一键为 `deptCode`（即 D-F3-02）。组织节点 ID 只作 dts-admin 内部外键（`scope_org_id`、`owner_org_id`、父子关系），不出现在 Keycloak、令牌、请求头、其他服务的库表或对外接口中 | 用户已定（2026-10-25） | D-F3-02 |
| D41 | MDM 覆盖整个集团 / 公司 / 研究院，DTS 的范围是研究所（二级单位）。DTS 中没有院级角色，`ROLE_INST_*` 都是研究所级 | 用户已定（2026-10-26） | 用户指示 |
| D42 | MDM 只向 DTS 推送本所数据。同步只做一致性检查：MDM 组织应能挂到配置的本所根下，挂不上的列入同步报告。推送中没有出现的 MDM 组织不停用，只列入同步报告；只有 MDM 明确下发停用状态的组织才停用 | 用户已定（2026-10-26） | 用户答复 |
| D35 | MDM 组织的编码、名称、上级只由 MDM 同步维护，DTS 中只能改本地属性（数据密级、联系人、说明）。DTS 可以新建本地部门（不常用），只能建在本所根之下，可以多层，但不能建在 MDM 部门之下。本地部门的编码创建后不可修改。MDM 同步不新建、不修改、不停用本地部门 | 用户已定（2026-10-26） | 用户答复 A |
| D36 | 人员分为 MDM 人员和本地人员，以 admin 新增的人员来源标记区分（`MDM` / `DTS`）。MDM 人员：MDM 状态为启用时，部门由 MDM 维护，DTS 中只读；MDM 状态为停用时（如返聘，管理员在 dts-admin 把此人设为“可用”），部门可在 DTS 修改，MDM 同步不覆盖；MDM 重新启用时，部门改回 MDM 的值并记审计。能否登录仍按现有规则由 DTS 决定（C90）。“MDM 已停用但仍可用”的人员，管理员用用户管理现有的“账号状态 + 院级状态”筛选查找和处理。本地人员（如实习生）的部门在 DTS 维护；三员、运维、服务账号可以不设部门 | 用户已定（2026-10-26） | 用户答复 2、B；C92 |
| D43 | MDM 人员的 ID 是 MDM 的 `userCode`，区分大小写，保存在 `admin_keycloak_user.person_code`；Keycloak 登录名由现有的 `KeycloakUsernameAllocator` 生成，规则不变（转小写；只差大小写的两个 ID 是两个人，后一个加后缀，C92）。MDM 同步要用的登录名已被本地人员占用时，不自动接管：跳过该人员，报告 `PERSON_ID_CONFLICT`，由管理员处理——确认是同一人则转为 MDM 人员，否则手工处理。实习生转正等情况由管理员手工处理（如在 MDM 账号上重新授权），F4 不提供自动转移 | 用户已定（2026-10-26，精简后） | 用户答复 3、C；C91、C92 |
| D37 | 本地编码以 `DTS-` 开头。新建本地部门时默认自动生成（如 `DTS-000123`），也可手工填写前缀之后的部分；“未分配”节点使用保留编码 `DTS-UNASSIGNED`。MDM 下发的编码带该前缀时拒收 | 用户已确认前缀不冲突（2026-10-26） | 用户答复 5 |
| D38 | MDM 编码按原值保存（去除首尾空白）；比较不区分大小写，仅大小写不同的两个编码不能并存；编码长度不超过 64（下游多数部门列为 `varchar(64)`）；所有编码不可修改、不可复用；MDM 停用的组织保留编码 | 建议，T01 确认 | C79；C91 |
| D39 | 审计与日志类表保留原始值，不改写。迁移时保留一份“旧 ID → 编码”对照表，供排查使用；本期日志页面不做换算显示 | 建议，T01 确认 | 审计不可改写 |
| D40 | 迁移完成后强制全部用户重新登录，让所有会话都带编码；之后入口不再接受 ID | 建议，T01 确认 | D34 |
| D44 | 存量迁移用升级脚本加备份表完成：先出只读报告，有无法换算的值、或换算后重复但授权内容不同的行，就停下等人工处理。迁移在升级停机期间执行：关闭对外入口，停 platform、analytics、ingestion 和前端，admin、PG、Keycloak 只在内部网络可用；不在 admin 里加窗口开关（原“迁移窗口”已去掉，C92）。每个库在一个事务里改完；重跑时按备份表跳过已处理的行，不另写完成标记；回滚只恢复迁移过的列，保住升级后的业务编辑。不建通用迁移框架、台账表和重试接口。前提是 T01 证明需要迁移的量不大；量大时再评估 | 用户同意精简方案（2026-10-26）；复核后改为停机执行 | C92 |
| D45 | F4 不修改 PKI 登录（admin `PkiChallengeService`、`PkiVerificationService`、`KeycloakApiResource` 的 `pki-login`，platform `PkiSessionTicketService`、`SecurityPkiService`、`/pki-session`，两个前端的 `koalPkiClient.ts` 与登录页证书部分），也不改 `security_pki_binding`。生产环境只用证书登录，口令登录只在测试环境开启，所以 F4 不修改任何现有账号的登录名 | 用户已定（2026-10-26） | 用户指示 |

## 3. 现状与影响面

现状证据见账本 C75–C92：

- Keycloak `dept_code` 有两条写入路径：MDM 同步写编码，DTS 页面编辑写节点 ID（C75），v2.2.1 起各版本都是如此（C76）。
- 手工建的组织和“未分配”节点没有编码（C77）；MDM 同步不处理这类节点（C78）。
- 平台判断资产归属时做字符串精确比较，另有四处“编码或 ID 都认”的兼容代码（C81）。
- MDM 人员同步时，先由 `KeycloakUsernameAllocator` 生成登录名，再按登录名匹配 Keycloak 用户；登录名被占用且占用者没有人员编码时，直接认领（C89、C91）。
- Keycloak 26.3.4 的用户名一律转小写保存、查找时也不区分大小写；只差大小写的两个 MDM 人员是两个人（C92）。

持久化部门值（Liquibase 扫描，T01 用实际库表复核）：

| 服务 / 库 | 要迁移 | 不迁移（D39 或非部门值） |
|---|---|---|
| Keycloak | 用户属性 `dept_code`；组属性新增 `dept_code` | — |
| dts-admin（库 `PG_DB_DTADMIN`） | `organization_node.dept_code` 补齐（无编码的手工节点自动生成本地编码）；`admin_keycloak_user.dept_code`；`admin_workflow_step.dept_binding`（T01 确认取值格式） | `scope_org_id`、`owner_org_id`（内部外键）；`person_profile`、`person_import_record`（来源原始数据） |
| dts-platform（库 `PG_DB_DTPS`） | `asset_ownership.owner_dept_code`；`asset_grant.grantee_id`、`catalog_dataset_grant.grantee_id/grantee_dept`（仅部门类型）；`bi_report_link.dept_codes`（列表）；`svc_token.subject_dept_code`；`catalog_dataset_access_request.owner_dept/requester_dept/target_dept`；`catalog_dataset_access_task.dept_code`；`catalog_lifecycle_request.owner_dept`；`catalog_lifecycle_control_action.requester_dept`；其余 26 张表的 `owner_dept` 列（清单见 T05）；合计 35 张表 | `catalog_metadata_change_log.actor_dept`、`bi_report_visit.dept_code`、`infra_external_run_log.owner_dept`（日志）；`portal_sessions.dept_code`（会话，D40 清空）；`infra_project_cockpit_row.dept`（PJM 业务部门名称，归 F3/T04）；`catalog_dataset_security_mapping.dept_field`（存的是字段名） |
| dts-analytics（库 `PG_DB_ANALYTICS`） | `analytics_screen.owner_dept_code`、`analytics_screen_template.owner_dept`、`analytics_public_link.dept`、`analytics_screen_access.grantee_id`（部门类型） | `analytics_query_trace.dept`、`analytics_explore_session.dept`（日志） |
| dts-ingestion（compose 中与 platform 同用 `PG_DB_DTPS`，T01 按运行配置核对） | `ingestion_task.owner_dept` | — |

库名均以目标环境运行中服务的生效配置为准，仓库中的默认值（`dts_admin` 等）不作依据，读取方式见 T01 第 0 步。

## 4. 接口与数据约定

| 类型 | 对象 | 关键字段 / 规则 |
|---|---|---|
| 编码 | `deptCode` | ASCII；长度 ≤ 64；比较不区分大小写；不可修改、不可复用（D38）。字符集由 T01 按 MDM 样本确定；本地编码以 `DTS-` 开头（D37） |
| admin 表 | `organization_node` | 新增 `master_source varchar(16)`（`MDM` / `DTS` / `RESERVED`）。迁移完成后（T05 收紧步骤）`master_source`、`dept_code` 设为 `NOT NULL`，并建唯一索引 `uk_org_node_dept_code_ci` on `upper(dept_code)`，替换区分大小写的 `uk_org_node_dept_code`；在此之前由应用检查不区分大小写的重复 |
| admin 表 | `admin_keycloak_user` | 新增 `person_source varchar(8)`（`MDM` / `DTS`），由迁移脚本回填，收紧步骤设为 `NOT NULL`；已有 `person_code` 保存 MDM 人员 ID（D43） |
| admin API | `POST /api/admin/orgs` | 新建本地部门。请求体 `{name, parentId, description, deptCode?}`：`deptCode` 省略时自动生成；填写时须带 `DTS-` 前缀且合法，否则 422 `DEPT_CODE_INVALID` / `DEPT_CODE_NAMESPACE`；重复（不区分大小写）→ 409 `DEPT_CODE_DUPLICATE`；上级不是本所根或本所根下的本地部门 → 409 `ORG_PARENT_NOT_ALLOWED` |
| admin API | `PUT /api/admin/orgs/{id}` | 改编码 → 409 `DEPT_CODE_IMMUTABLE`；改 MDM 组织的名称或上级 → 409 `ORG_MANAGED_BY_MDM`；本地部门改上级同样须满足 D35；本地属性对所有组织可改 |
| admin API | `DELETE /api/admin/orgs/{id}` | 只能删本地部门，沿用现有删除保护；MDM 组织 → 409 `ORG_MANAGED_BY_MDM`；保留节点 → 409 `ORG_RESERVED` |
| admin → 其他服务 | `GET /api/admin/platform/orgs` | 节点 `{deptCode, name, parentCode, status, masterSource, id}`；下游只用 `deptCode` 作键，`id` 仅供排序。字段与规则写入 `assets/f4-org-master-contract.md`（R43） |
| admin 用户 | 新建 / 更新 / 审批 | 写入 Keycloak `dept_code` 的值只能是启用组织的 `deptCode`；组织无编码 → 422 `ORG_CODE_REQUIRED`；组织已停用 → 409 `ORG_DISABLED`；MDM 人员在 MDM 启用时改部门 → 409 `PERSON_DEPT_MANAGED_BY_MDM` |
| admin 人员 | 同名冲突（D43） | 分配器中“占用者没有人员编码就直接认领”的分支改为：占用者是 MDM 人员（`person_source='MDM'`）才认领并补写人员编码；是本地人员或来源未回填时，跳过该人员，记 `PERSON_ID_CONFLICT`，在用户管理中列出。管理员确认是同一人时，把该账号的来源改为 `MDM` 并写入人员编码（经现有审批，审计 `PERSON_CONFIRMED_AS_MDM`） |
| 审计 | 新增审计动作 | `DEPT_CODE_UNRESOLVED`、`PERSON_ID_CONFLICT`、`PERSON_CONFIRMED_AS_MDM`、`PERSON_DEPT_RECLAIMED_BY_MDM`，以及组织新建、修改、删除和迁移脚本的执行与回滚，均按 D2 在 dts-admin 审计资源字典中登记，不得落入“未分类” |
| Keycloak | 用户属性与组属性 | 用户 `dept_code` = 有效编码或不设置；组属性新增 `dept_code`；协议映射不变 |
| 登录入口 | forward-auth 输出 `X-DTS-Dept-Code` | 只输出组织目录中存在且启用的编码；其他情况不输出该头，并记审计 `DEPT_CODE_UNRESOLVED`。目录缓存中找不到时先重新读取一次再判断。`PlatformContext` 只读该头（依赖 FR01） |
| 写入校验 | platform / analytics / ingestion | 客户端提交的部门值必须是目录中的有效编码，否则 422 `DEPT_CODE_UNKNOWN`；能从登录上下文取得部门的，由服务端取值 |
| 迁移脚本 | 并入 `bin/dts-upgrade` | 子命令 `report`（只读报告）、`apply`（执行）、`rollback`（从备份恢复）；规则见 T05 |
| 迁移数据 | 各库新增 `f4_dept_code_backup(run_id, table_name, row_key, row_data jsonb, after_values jsonb, action, migrated_at)` 与 `f4_dept_code_legacy_map(old_value, dept_code)` | `row_data` 保存整行原值；`after_values` 只记改写的列及新值，回滚按这些列比较并恢复，不整行覆盖业务数据。`(run_id, table_name, row_key)` 唯一，已有就不再写，重跑不会覆盖第一次的原值。Keycloak 用户也记在 admin 库的这张表里（`table_name` 写 `keycloak_user`，T05）。不另写完成标记或状态；对照表永久保留（D39） |
| 人工处理清单 | `dept-code-resolutions.csv` | 由 `report` 生成：已填好 `table_name,column_name,row_key,element_key,old_value`，并附名称、创建人、创建时间等便于判断的只读列；业务只填 `action(MAP/CLEAR),target_dept_code,decided_by,note`。`row_key` 为 T01 确定的主键，列表中的值再用固定位置或键 `element_key` 定位，普通列留空。执行时必须同时对上记录位置和原值，不按 `old_value` 全局替换；同一个数字在不同记录里可以分别处理。`CLEAR` 只用于 T01 确认清空后不会扩大权限的可空业务列，部门授权键和组织编码不能清空。人员来源清单仍为 `username,person_source` |

换算规则（T05），按顺序判断，命中即停：

1. 同时等于某个组织 ID 和另一个组织的编码 → 人工处理（报告中列出）；
2. 值是有效编码 → 不变；
3. 等于某个组织 ID → 换成该组织的编码；
4. 其他 → 人工处理。

改写后与同表已有行在唯一约束上重复时，先比较影响授权效果的字段：`asset_grant` 比较 `valid_from`、`valid_to`、`level_override`（权限本身已在唯一键 `uq_asset_grant_asset_grantee_perm` 内）；其他有唯一约束的表由 T01 逐表写明要比较的字段。字段都相同，才保留已有行、备份后删除改写行；有差异时列出两行及差异并阻止 `apply`，由业务经现有授权管理流程处理后重跑报告，不能按“已有行优先”悄悄丢掉有效授权。完成后的复检不再用旧 ID 猜测编码，只校验有效编码、无待处理项及 T05 的完成条件。

## 5. UI/UX 规格

不新增菜单。

| 页面 | 变化 | 状态 |
|---|---|---|
| admin 组织机构 `/admin/orgs`（`org-management.tsx`） | 列表增加“部门编码”“来源（MDM / 本地 / 系统保留）”两列；“新建部门”在本所根和本地部门上可用，在 MDM 部门上不可用；编码默认自动生成；MDM 组织的改名、移动、删除按钮置灰，提示“由 MDM 维护”；所有编码只读；同步报告中“本次推送未包含”的组织带提示标签 | 空：引导“请先完成 MDM 组织同步”；错误：就地显示接口返回原因 |
| admin 用户管理（`user-management.tsx`、`user-management.modal.tsx`） | 部门显示“名称（编码）”，人员带来源标签（MDM / 本地）；MDM 人员在 MDM 启用时部门只读；列表顶部显示待处理的同名冲突，可选择“确认是同一人” | 选到无编码或停用组织时显示对应原因 |
| platform 部门下拉（`DeptSelect`、资产归属页等） | 选项的值为编码，本地部门同样列出；遇到未识别的旧值显示“未识别部门值” | 提交未知值时显示 422 原因 |
| 升级报告 `om.html` | 新增“部门编码迁移”一节：各库各列的换算数、无法自动处理的值、自动生成编码的手工组织（其中挂在 MDM 部门下的单独列出）、人员来源回填结果与无法判断的账号、重复行数、门禁结果 | 门禁未过时显示原因；提示迁移后全部用户需要重新登录 |

操作走查：

- **现场升级**：执行只读 `report` → 业务在生成的清单中按行处理，并处理授权差异 → 再次 `report` → 升级停机：关闭对外入口，停 platform、analytics、ingestion 和前端 → `apply`（中断后重跑，跳过已处理的行）→ 强制重新登录 → 重启 dts-admin 收紧约束并检查 → 复检写 COMPLETE → 启动各服务、打开对外入口，在 admin 手工触发一次 MDM 拉取 → 抽查页面。脚本在 `apply`/`rollback` 前检查容器状态，不满足停机条件时拒绝执行。
- **日常**：在本所根下新建本地部门，再在其下新建一层 → 新建一名实习生并选择该部门 → 实习生用证书登录，在 platform 中新建资产，其归属部门为该本地编码。

浏览器兼容 Chrome 95，现场用麒麟浏览器打开 `om.html`。生产环境验收用证书登录。

## 6. Task

| Task | 产出 | 依赖 | 估算（人日） | 状态 |
|---|---|---|---|---|
| [T01](T01-现场部门数据画像与规则确定.md) | 只读摸底：存量规模（决定 D44 是否成立）、D38–D40 确认、编码格式与长度、人员来源回填规则、库表与唯一约束清单、只差大小写的人员数 | 授权的只读访问 | 1.5–2 | READY |
| [T02](T02-组织编码与维护权.md) | admin 组织：按来源区分维护权、本地部门规则与本地编码、MDM 前缀拦截、一致性报告、停用处理、保留节点、组属性、组织页 | T01 | 3–4 | DRAFT |
| [T03](T03-人员部门与Keycloak属性只写编码.md) | admin 用户与 Keycloak 只写编码；人员来源标记；MDM 停用期间部门由 DTS 维护；同名冲突只报告不接管；删除前后端按 ID 查部门、按 ID 回显的旧逻辑 | T01、T02 | 3–4 | DRAFT |
| [T04](T04-登录入口与全部写入口只认编码.md) | forward-auth 校验、`PlatformContext`、清理目录 ID 补值及既有兼容代码、客户端部门值校验 | T01、T02；FR01 | 5–7 | DRAFT |
| [T05](T05-存量迁移升级与回退.md) | 迁移脚本（报告、执行、回滚）、备份表与对照表、Keycloak 属性改写、升级顺序、强制重新登录、收紧约束 | T01–T04 | 4–6.5 | DRAFT |
| [T06](T06-测试设计与混合数据样本.md) | F4-TC01–F4-TC23 与混合数据样本 | 本文档 | 1.5–2 | READY |
| [T07](T07-集成页面与升级演练验收.md) | 运行实例集成、页面验收、84.99 备份副本升级演练与回退 | T02–T06 | 2.5–3 | DRAFT |

合计 20.5–28.5 人日，仍为初步预算，不含业务方人工处理和现场窗口的等待时间。READY 的只有 T01（执行需要用户授权访问）和 T06。T05 以 T01 证明迁移量小、升级停机可行为前提（D44）；按行处理清单、授权差异检查和中断后重跑都在 T01 后复核估算，去掉通用框架不等于这些已验证。

顺序：FR01 修复 → T01 + T06 → T02 → T03、T04 并行 → T05 → T07。F3 的 T02 及之后的编码以本 Feature 的接口约定和写入校验为准，在 T04 完成前不得开始；F3 在现场启用的前提是 F4 升级已写 `DEPT_CODE_UNIFIED=COMPLETE`。

## 7. Definition of Ready（Feature 级）

- [x] 目标可验收：§1 与 R36–R44
- [x] 接口与数据约定已写出：§4（编码字符集待 T01 确定）
- [x] 端到端流程已理清：MDM / DTS 本地维护 → admin 组织与人员 → Keycloak → forward-auth → platform / analytics / ingestion 读写 → 迁移脚本 → 升级报告
- [x] UI 位置已明确：§5
- [x] 维护权与精简决定：D33–D37、D41–D45 已由用户确定
- [ ] 其余决策：D38–D40 待 T01
- [ ] 现场摸底：T01 未执行

## 8. 完成标准

- R36–R44 对应用例（[F4 测试方案](../../it/f4-test-plan.md)）在同一正式包上通过；
- 迁移后登记列中的非空部门值都是有效编码；只有 T01 明确允许为空的业务字段可保留空值，空值不代表全所授权；同名冲突已处理；
- 全仓检索不到“编码或 ID 都认”的匹配逻辑（检索方式见 T04）；F4 的改动不包含 D45 列出的 PKI 文件；
- 84.99 备份副本完成升级演练和回滚；
- 源码与测试、正式交付包、容器部署、页面验收四类结果分别记录。

## 9. 非目标

- 对外发布主数据服务 API（后续 Feature，本期只写组织数据约定）；
- 人员主数据的对外约定；
- 实习生转正、返聘等小概率情况的自动处理（管理员手工处理）；
- 只差大小写的两个 MDM 人员用证书登录时可能登进对方账号的问题（D45 不改 PKI 登录，记为已知风险，C92）；
- PJM 业务部门名称与编码的对应关系（归 F3/T04）；部门树继承、跨部门授权（F3 候选）；
- 修改 PKI 登录、Keycloak 登录流程或协议映射名称。
