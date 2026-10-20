# 第二阶段操作手册：保留大屏、用户并接续现场配置

适用背景：v2.2.3 已正式部署，旧 PG 已复制到目标，第一阶段容器检查通过。本阶段不重新拷库、不清空业务表。旧 dbt 模型可另行重建，**大屏定义、版本、授权、原用户、查询/数据源及其业务仓库依赖必须保留**。

脚本使用 Bash、Docker/Compose 和 GNU 命令，数据库检查通过 PG 容器内的 psql 执行，无需宿主机 Python、jq 或 psql。开发、提交和附件打包仍在远程开发目录进行；现场使用完整、已校验的正式工具附件。配置写入步骤 05、回滚步骤 90 仅供经确认的维护窗口执行，本次编写工具不等于已获准修改当前运行环境。

## 一、先区分三类检查

| 检查 | 证明什么 | 不能替代什么 |
| --- | --- | --- |
| 第一阶段容器健康 | 常驻服务运行、初始化成功、镜像正确 | 业务数据保留、旧密钥可解密 |
| 本阶段清单与文件校验 | 旧字段指纹、迁移内容和数值权限一致 | 实际登录、查询、播放及权限正确 |
| 原用户真实页面验收 | 旧链接、数据和业务操作可用 | 未覆盖大屏、未测试角色和调度场景 |

保持旧环境编辑/发布、用户同步、上游回调及任务写入冻结；目标 MDM 自动同步及 DAG 保持暂停。`--writes-frozen` 是操作员对实际维护状态的声明，脚本不会自动证明外部写入已停止。不带该参数生成诊断副本，05 和正式业务对账拒绝据此放行。

## 二、通用设置

在每台相关节点按实际目录填写设置，放在工具包外。不要把产品 `.env` 当作 Shell 执行。

```bash
export DTS_PHASE2=/data/dts-upgrade-tools/upgrade/v2/phase2
install -d -m 700 /data/dts-upgrade-evidence
cp "$DTS_PHASE2/00-settings.sh" /data/dts-upgrade-evidence/phase2-settings.sh
chmod 600 /data/dts-upgrade-evidence/phase2-settings.sh
vi /data/dts-upgrade-evidence/phase2-settings.sh
source /data/dts-upgrade-evidence/phase2-settings.sh
```

- `DTS_PHASE2_TARGET`、`DTS_PHASE2_PG`：目标正式部署根及 PG 容器，本次为 `/data/dts-stack`、`dts-stack_dts-pg_1`。
- `DTS_PHASE2_OLD_ROOT`、`DTS_PHASE2_OLD_PG`：原部署根及原 PG 容器，本次旧机为 `/opt/s10-stack/06patch`、`06patch_dts-pg_1`。同机切换时按实际旧目录和项目名填写。
- `DTS_PHASE2_CASE`：本次维护唯一外部目录，替换 `CHANGE_ME`，所有步骤保持同一值。证据/计划不得位于部署目录内，也不能是部署目录的父目录。
- `DTS_PHASE2_COMPOSE_FILES`：目标正式 Compose 文件列表，包含现场使用的 override，顺序与实际一致。

输出含私有配置、密钥或内容指纹，均限制为操作用户私有。不要提交到 Git 或贴出完整 inspect、`.env`、YAML 差异。确认磁盘能容纳源副本、目标 before/candidate、同盘执行副本及第一阶段 PG/镜像备份。

## 三、步骤 01：取得复制截点对应的业务清单

旧机在写入冻结、旧 PG 停止复制之前执行：

```bash
bash "$DTS_PHASE2/01-capture-preservation.sh" before "$DTS_PHASE2_OLD_PG" \
  "$DTS_PHASE2_CASE/before" --writes-frozen
```

目标在冻结业务写入时执行，不能覆盖已有输出：

```bash
bash "$DTS_PHASE2/01-capture-preservation.sh" after "$DTS_PHASE2_PG" \
  "$DTS_PHASE2_CASE/after" --writes-frozen
```

输出 5 份排序清单和校验和：

| 文件 | 范围 |
| --- | --- |
| `screens.tsv` | 大屏、发布版本、访问授权的原有字段 |
| `admin.tsv` | 原用户、人员、组织、自定义角色及分配关系 |
| `keycloak.tsv` | S10 身份、凭据、角色映射和组成员 |
| `dependencies.tsv` | 数据源、查询卡片、仪表盘及布局、公开链接、分析用户、目录、虚拟数据集、权限图 |
| `identityextras.tsv` | S10 用户属性、required action、角色定义及组定义 |

SQL 在只读一致性事务内执行，数据库中计算内容指纹，不导出完整 SQL/大屏 JSON、密码或公开 token。新增依赖 SQL 保留已核对的 06patch 字段，仅排除确实不存在于 06patch 的新版字段。字段变化仍须对照原因，不能以忽略新字段为名删除旧字段。MD5 用于内容比较；附件/副本完整性使用 SHA256。

三个库的共同截点依赖外部写入冻结。**当前旧机继续运行后的清单不能冒充当初复制时的 before。** 如果旧 PG 已拷入而此前未采集，应从该次备份的隔离副本补取，或使用已保存且匹配 SQL 版本的冻结清单；不要重新覆盖当前新库、编造冻结声明或启动同用途临时应用容器。隔离恢复须使用正式部署方案另行安排。

## 四、步骤 02：对账，差异必须逐项解释

将旧机的 before 作为独立目录复制到比较节点，先校验文件，再运行：

```bash
bash "$DTS_PHASE2/02-compare-preservation.sh" \
  "$DTS_PHASE2_CASE/before" "$DTS_PHASE2_CASE/after" \
  "$DTS_PHASE2_CASE/comparison"
```

检查冻结声明、before/after 身份、五份 SQL 版本及采集校验和；5 项都 MATCH 才通过指纹比较。非空差异保存为受限 `.diff` 并返回失败。旧的三清单格式需以当前同一工具附件重新采集，不能手工补空文件。

由于客户尚未安排业务冻结，正常运行系统的诊断快照只能用于排查，不能据此宣布正式对账通过。

## 五、步骤 03：保存旧站点文件

尽可能与旧 PG 复制使用同一冻结窗口，在原服务尚可读取其 PG 身份时执行：

```bash
bash "$DTS_PHASE2/03-export-site-files.sh" \
  "$DTS_PHASE2_OLD_ROOT" "$DTS_PHASE2_OLD_PG" \
  "$DTS_PHASE2_OLD_BUNDLE" --writes-frozen
```

仅复制以下已存在路径，保留数值属主、权限并校验内容：

- `.env`、`config/mdm/`。
- `data/mdm/`：既有 MDM 文件/状态，不代表可以重放同步。
- `services/dts-platform/upload/`、`services/dts-platform/drivers/`、`services/dts-admin/vendor/`。

同时记录源 PG 的集群 system identifier。04 要求目标来自同一 PG 集群，防止把另一个站点的密钥套到当前库。导出不包含 PG、镜像、Kafka/ES 卷、全部 `data/`、全部证书或外部存储。PG/镜像备份沿用第一阶段，证书及其他资源按实际挂载另行备份核验，不能直接覆盖新域名证书。

若原 PG 已停机/删除容器，03 无法在线读取身份：使用维护前保存的完整 old-site 副本，不把当前新配置当作旧配置。没有对应副本时先补齐来源证据，不能绕过集群检查；现场应将本步骤前移到停止原服务之前。

将完整 `old-site/` 连同清单复制到目标外部证据目录，不能只取 `.env`。复制后校验：

```bash
(cd "$DTS_PHASE2_OLD_BUNDLE"; sha256sum -c SHA256SUMS)
```

## 六、步骤 04：只生成迁移预览

```bash
DTS_PHASE2_COMPOSE_ARGS=()
for DTS_PHASE2_FILE in "${DTS_PHASE2_COMPOSE_FILES[@]}"; do
  DTS_PHASE2_COMPOSE_ARGS+=(--compose-file "$DTS_PHASE2_FILE")
done
bash "$DTS_PHASE2/04-plan-site-migration.sh" \
  "$DTS_PHASE2_OLD_BUNDLE" "$DTS_PHASE2_TARGET" "$DTS_PHASE2_PG" \
  "$DTS_PHASE2_PLAN" "${DTS_PHASE2_COMPOSE_ARGS[@]}"
```

此步不修改部署，生成 before、candidate、数值权限/内容指纹、实际镜像清单和整个计划的 SHA256。已有计划不覆盖；失败保留目录查原因，再用新编号生成计划。

迁移规则：

| 对象 | 处理 |
| --- | --- |
| 六项旧库密钥 | 复用根目录 `site-secrets.sh plan`，保留 Airflow Fernet、分析/基础设施加密、两个 OAuth client secret、OpenMetadata JWT secret |
| `PG_*` | 旧键与目标不一致/缺失时停止，单独核实角色、密码及库名，不自动重置数据库 |
| 旧独立 metrics 的三项 PG 键 | 仅当目标没有该键、正式 Compose 完全无 metrics/该键引用时，记入 `pg-legacy-keys.tsv`；源副本和数据库保留，不写入目标。其他 PG 缺失/冲突仍停止 |
| `IMAGE_*`、目标域名、路径、新版其他设置 | 保留目标；不套用旧镜像 tag 或整份替换旧 `.env` |
| MDM 环境参数 | 继承原有业务参数及 token；强制 enabled=false，storage/log path 保留目标设置 |
| `config/mdm/` | 保留新版新增文件，旧文件覆盖同名候选配置；必须私下审查 YAML 内容和兼容性 |
| 上传资源、MDM 文件、驱动/vendor | 补充缺少文件；已有同名文件内容不同即停止，不能自动选择旧文件覆盖新版 |

审查 `env-keys.tsv`（只含键名与变化状态）、`paths.tsv`、`candidate/config/mdm/` 及 before/after 权限指纹。确认旧 YAML 没有遗留旧宿主机路径或冲突默认值。**把 MDM 参数写进 `.env` 不代表 Compose 已向容器转发它**：逐项核对正式 Compose 的 environment/插值与 `SPRING_CONFIG_IMPORT`，缺少转发须回源码通过正式交付修复，不能现场补容器环境或改代码。

大屏图片可能来自数据库、外部 URL、对象存储或其他自定义挂载。上述固定目录不代表覆盖全部依赖；按 `ACCEPTANCE.md` 清单补齐外部访问、证书和资源验证。同名资源冲突时保留两份、核实来源，重新生成经过审查的副本/计划，不删除差异以换取通过。

## 七、步骤 05：维护窗口内应用已审查计划

先确认正式工具附件版本、第一阶段 PG/镜像备份与回滚依据，冻结入口和外部写入；通过第一阶段 91 停目标项目。以下需要原有已填写的 `DTS_V2_SETTINGS`：

```bash
export DTS_V2_SETTINGS=/data/dts-upgrade-work/site-settings.sh
bash "$DTS_PHASE2/../phase1/91-stop-services.sh" --yes
bash "$DTS_PHASE2/05-apply-site-migration.sh" "$DTS_PHASE2_PLAN" --reviewed --yes
```

05 不代替人的变更确认。它会再次校验计划、冻结来源、目标停止状态、相关挂载/镜像使用、实际 Image ID 和全部目标文件的内容/数值权限。任何生成计划后的变化都停止；Docker 状态读取失败也不能按已停机处理。

按路径在同盘私有 `.dts-phase2-*` 目录暂存候选和原文件，再逐项改名；执行回执在 `site-plan.execution/`。本步骤不更新数据库、不改镜像、不启动应用。返回失败时保留现场，使用 90 处理，不直接重跑 05。

## 八、步骤 06：核验文件，再启动和验收

```bash
bash "$DTS_PHASE2/06-verify-site-migration.sh" "$DTS_PHASE2_PLAN"
# 使用第一阶段的正式 Compose 启动入口和当前已填写设置。
bash "$DTS_PHASE2/../phase1/07-start-all-containers.sh" --yes
```

随后验证容器。第一阶段 08 产生不可覆盖的回执，如果已有 `runtime-after.tsv`，先把它**改名留存**再运行；不要覆盖旧记录冒充新验收。镜像、目录或项目若已改变，重新制定维护计划，不篡改完成标记。

```bash
# 仅在原回执存在时改名，名称须是未使用的新名称。
# mv "$DTS_WORK_ROOT/runtime-after.tsv" "$DTS_WORK_ROOT/runtime-before-phase2.tsv"
bash "$DTS_PHASE2/../phase1/08-verify-all-containers.sh"
```

完成 [ACCEPTANCE.md](ACCEPTANCE.md) 的实际用户、大屏、链接、查询、资源、MDM 和调度检查。配置应用后，重新采集一个新的 after 目录并比较；不得覆盖先前快照。MDM 与 DAG 保持暂停直至相关业务验收完成；恢复时只做已核实的小批次，不批量取消暂停或自动重放历史 MDM 文件。

## 九、90：回滚本轮站点文件

目标服务须停止，部署内容仍应与本轮 candidate 一致。若恢复运行后产生新文件/新业务写入，脚本拒绝直接覆盖，先保留增量并制定恢复方案。

```bash
export DTS_V2_SETTINGS=/data/dts-upgrade-work/site-settings.sh
bash "$DTS_PHASE2/../phase1/91-stop-services.sh" --yes
bash "$DTS_PHASE2/90-rollback-site-migration.sh" "$DTS_PHASE2_PLAN" --yes
```

90 处理完整应用、写回执后尚未改名、原文件已改名但候选尚未就位等中断状态，先核查全部已涉及路径再逆序恢复。失败副本及回执保留，服务不自动启动。回滚再次中断或原文件位置不明时停止人工核对，不盲目重跑。

这只恢复本轮配置/资源，不回退 PG、应用镜像或自动数据库升级。完整退回 06patch 需要对应旧镜像、旧配置和升级前 PG 冷备，不能让旧应用直接连接已升级的新库。

验证记录见 [TEST-REPORT.md](TEST-REPORT.md)，历史演练与业务边界见 [保留范围与验收](../../PRESERVATION-ACCEPTANCE.md)。

旧库导致 platform/ingestion 的 Liquibase 退役迁移停止时，先按 [旧建模升级准备](LEGACY-MODEL-RETIREMENT.md) 使用 07 脚本；该步骤适用于旧模型配置可重建的场景。
