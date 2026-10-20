# 已复制 06patch 旧库后的升级准备

适用场景：新节点已安装 v2.2.3，已将**停机一致性复制**的 06patch PG data 放到新节点；PG 可以启动，但 platform 或 ingestion 的 Liquibase 退役迁移停止。旧 Airflow 调度及 dbt 工作流确认不再使用，允许重建旧模型配置；必须保留大屏、原用户和大屏查询使用的实体业务表。

本步骤处理的是 `dts_platform` 中的旧建模元数据，不是修复 PG 文件属主，也不要求第一阶段所有容器已通过。PG 仍无法启动时，先按第一阶段修复权限。脚本在鲲鹏、麒麟 OS 上使用 Bash、Docker 和 GNU 工具；数据库工具直接使用现有 PG 容器，无需宿主机 Python、Java、psql 或联网安装。

脚本为 [07-prepare-legacy-model-retirement.sh](07-prepare-legacy-model-retirement.sh)，没有隐藏的 lib.sh 依赖；工具文件应放在部署目录外。本脚本不执行版本发布、容器启动或 Airflow 数据库重置。

## 1. 设置变量并核实目标

以下为现场新节点示例，必须按实际项目、Compose 文件名及容器名填写；使用同一组正式 Compose 文件和 override，不切换项目名。

```bash
export DTS_NEW=/data/dts-stack
export DTS_PHASE2=/data/dts-upgrade-tools/upgrade/v2/phase2
export DTS_PG=dts-stack_dts-pg_1
export DTS_DB=dts_platform
export DTS_CASE=/data/dts-upgrade-evidence/retire-$(date +%Y%m%d-%H%M%S)
install -d -m 700 "$DTS_CASE"

docker inspect "$DTS_PG" --format '{{.Name}} {{.Config.Image}} {{.State.Status}}{{range .Mounts}}{{printf "\n%s -> %s" .Source .Destination}}{{end}}'
```

确认挂载的是**新节点已经复制过来的 PG data**，不是旧节点原库。本脚本会记录集群标识和挂载，但无法自动证明源库已停机复制，也不能靠相同的集群标识区分源与副本；`--copied-pg` 是操作者对此的确认。

升级前应已有完整 PG 冷备和原镜像备份，沿用第一阶段 02、03 的流程。旧节点保持停用，禁止旧、新两套调度同时写业务库。缺少停机一致性副本时应先重新准备，不靠本脚本修复在线拷贝的数据文件。

## 2. 预览，数据库只读

只要 PG 已运行，就可以先预览；不自动停止任何服务。

```bash
bash "$DTS_PHASE2/07-prepare-legacy-model-retirement.sh" \
  preview "$DTS_PG" "$DTS_DB" "$DTS_CASE/preview"
```

查看 `PREVIEW ... rows=...`：模型计划、SQL 模型、版本、评审、两种旧资产授权关系，以及有非空 dbt selector 的采集任务数。预览使用只读事务，不创建归档、不清空配置。

未知依赖、额外旧语义模型、ModelSpec 关联、其他旧资产审计/血缘数据等会导致停止，需要单独评审；不要通过删约束、删视图或删审计记录来绕过。此脚本不声称覆盖所有定制版本。

## 3. 保留 PG，停止其他目标容器

在已批准的维护窗口，冻结入口、外部同步和数据库写入。下面展示单个 legacy 文件的操作；有 override 时必须带全原有参数。

```bash
cd "$DTS_NEW"
# 若现场不使用 legacy 文件，请替换为正在使用的正式文件。
docker-compose -f docker-compose.legacy.yml stop
docker-compose -f docker-compose.legacy.yml up -d --no-deps dts-pg
```

等待 PG 就绪。此时仅保留该项目的 PG 运行，其他容器保持停止。脚本会核查项目内其他容器和目标库连接；不会自动停止容器或杀数据库会话。外部自动写入仍须由操作者冻结。

如果还需要保留大屏、用户的比较清单，可在此时使用本目录 `01-capture-preservation.sh` 采集 before；按其说明传入真实的写入冻结声明。

## 4. 执行归档与清理

```bash
bash "$DTS_PHASE2/07-prepare-legacy-model-retirement.sh" \
  apply "$DTS_PG" "$DTS_DB" "$DTS_CASE/apply" \
  --copied-pg --old-models-unused --yes
```

`preview` 和 `apply` 必须使用不同的全新输出目录。脚本先生成 `dts_platform.before.dump`，检查归档目录并保存 SHA256，然后在一个数据库事务内：

1. 重新检查依赖，锁定涉及表，创建本次专属 `dts_v223_retire_*` 归档 schema。
2. 归档旧模型计划、SQL 模型、版本和评审；归档 `MODELING_PLAN`、`MODELING_SQL_MODEL` 两类资产的授权/归属记录。
3. 归档所有非空旧 dbt selector，包括实际任务 ID 和原值，不限制固定 ID 或 tab 名。
4. 双向逐行比对归档与源；通过后清理上述旧模型元数据，只清空采集任务中已归档的两个 selector 字段。

采集任务本身、其他资产授权、大屏数据库、用户/Keycloak 数据库、业务实体表、配置文件、DAG 文件和 Liquibase 历史不由本脚本修改。**dbt 曾经生成、但大屏仍在查询的业务表必须继续保留。**

显示 `PASS apply` 只代表准备步骤完成，不代表应用迁移和大屏验收通过。失败时数据库事务会回滚；如果发生断网等无法确定提交状态的情况，先核查归档及数据库状态，不覆盖证据盲目重试。没有剩余支持范围内的旧记录时输出 `NOOP`。

## 5. 启动新版服务并验证

使用原有正式发布/启动流程，先启动依赖和 platform、ingestion，观察 Liquibase 完成；再启动其他服务。不要在准备脚本中顺带重建或清空 Airflow 库，也不要自动重放旧 DAG。

例如，仍使用同一组正式 Compose 参数查看日志：

```bash
cd "$DTS_NEW"
docker-compose -f docker-compose.legacy.yml up -d dts-platform dts-ingestion
docker-compose -f docker-compose.legacy.yml logs --tail=200 dts-platform dts-ingestion
```

新 Airflow 的调度初始化、DAG 发布按正式部署步骤单独完成，保持调度暂停直到业务验收。旧 DAG 若通过持久化目录保留，必须先制定文件处理方案，不能因数据库配置已清理就认为旧 DAG 不会被加载。

重新采集大屏/用户清单，与 before 比较；再使用原用户登录，打开已有大屏链接，检查图表查询、图片资源和权限。大屏依赖的连接密钥、MDM 配置及上传文件迁移仍按本目录原有步骤执行，本脚本不替代这些操作。

## 6. 证据与回退

每次输出目录包含脚本哈希、目标身份、SQL、执行日志、校验和；执行模式另有本次完整 `dts_platform` 逻辑备份。目录含业务数据，保持私有，不提交到 Git。

单次 SQL 出错会回滚本次归档和清理。准备步骤已经提交、但尚未运行新版迁移时，可从该批次逻辑备份在**另一个独立库**恢复并核查原记录，再安排目标恢复；不要向仍有新业务写入的库直接覆盖恢复。

新版迁移删除旧表/字段后，要整体回退 06patch，应停止新版，使用匹配的升级前 PG 冷备、旧配置和旧镜像。单个 `dts_platform.before.dump` 不包含其他库及角色，不能替代整个版本的回滚备份；也不能把旧应用直接连到已经升级的库。

`--rehearsal` 只供独立测试库使用，要求数据库名为 `dts_rehearsal_*`；它仅豁免同项目其他应用容器的停止检查，不豁免目标库连接、依赖和归档校验。现场 `dts_platform` 不接受该参数。

## 实测记录（2026-10-20）

在 116.204.84.99 的鲲鹏 aarch64、麒麟 V10、Bash 5.0、Docker 18.09 环境，使用实际 06patch `dts_platform` 导出的独立测试库验证：

- 14 项检查通过，覆盖确认参数、运行容器拒绝、业务库禁用 rehearsal 参数、输出目录不可覆盖、依赖视图/索引/外键、归档保留、重复执行、已升级库预览，以及事务失败后的整体回滚。
- 演练样本的 14 条 SQL 模型、1 条计划、1 条版本、两组各 98 条旧资产关系及模拟旧 selector 已归档；采集任务仍有 3 条，独立模拟业务实体表保留。
- 逻辑备份已真实恢复到另一个独立库，原模型和 selector 数据核对通过。
- 使用当前部署 JAR 的完整 master.xml，platform、ingestion 的 Liquibase 均成功，退出码都是 0；05、07 和 ingestion 03 均为 EXECUTED。
- 现用 dts_analytics 大屏、dts_admin、Keycloak 的测试前后指纹一致；本次没有重启或更新现用业务服务。

验证只覆盖数据库准备和迁移层，未做新版应用完整启动、浏览器或客户现场数据验收。本次未生成正式交付包，也未发布部署变更。

脚本 SHA256：`f8e04f1000d17421a8972236d294f472588166a702d0b4ea3f04ca16102f5c30`。

私有详细日志在验证服务器 `/data/dts-upgrade-evidence/retirement-script-20261020-run01/`；测试库和临时凭据文件在结束时清理，备份、回执及日志保留。

## 补充：首次启动已失败的旧库（2026-10-20 晚）

上述验证用的是未启动过新版的 06patch 导出库。现场和 84.99 冷复制模拟都是先启动了一次：platform 执行到 `20260801_05` 中止前，已经跑过 `20260724_09_sql_model_spec_binding`，`modeling_sql_model` 上因此多出两个产品触发器。07 原先只放行删除保护 `trg_modeling_sql_model_spec_delete_guard`，遇到同一 changeset 创建的 `trg_modeling_sql_model_spec_binding`（BEFORE INSERT/UPDATE）即报 "Custom triggers require review"，导致 phases3 check 失败。

现按名称与函数定义 MD5（`7fdbd3742cc3551219582b42944cde26`）一并放行该触发器；它不会被 07 的 DELETE 触发。其他未知触发器、外键、视图仍然拒绝。

在 84.99 模拟库（platform 停在 `20260801_05`，ingestion 已完成 `20260801_03`）上，修改前 phases3 check 失败于上述触发器；修改后 check 通过，预览为旧计划 1、SQL 模型 14、计划版本 1、旧资产授权与归属各 14，选择器已退役。
