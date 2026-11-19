# 1107 现场至 20261120 光盘文件更新清单

部署根目录为 `/data/dts-stack`。下表路径均相对该目录。光盘根目录的 `dts-upgrade-lite.sh` （盘根另提供同内容的 `dts-upgarde-lite.sh`，两者任选一个）使用随盘 `dts-stack/bin/dts-upgrade-lite`，可通过 Bash 从只读介质运行。镜像暂留空，光盘当前用于文件审阅。

## 制盘核对

- [ ] 运行文件基线为 25.38 实际同步包（1107 基础源码 `96361d08dcf203883ae74ff91ca5463c7d65bd35`）。用 84.99 上 `/var/tmp/dts-1107-sync-xy1n1y3q/release/extra/files-checksums.txt` 对照本批正式运行包。目标源码以随盘 `extra/release-manifest.json` 的 `sourceCommit` 为准。
- [ ] 代码冻结后重新核对最终提交的运行文件，特别是 Compose、版本配置、Airflow 和 dbt。若有变化，重新从正式运行包提取、更新本清单。正式镜像在 84.99 从相同干净提交按 `imgversion.conf` 构建，将选定归档放入 `images/`。
- [ ] 对照 1107 的 9 个 DTS 镜像及新增的 dts-dataservice 按组件核定最终范围，包含共用依赖变化；同 tag 仍需比镜像 ID。候选为平台、平台前端、管理端、管理端前端、接入、分析、数据服务、dbt、Airflow 和 Addax。逐一记录选入或沿用依据。
- [ ] 用最终目标 SHA 在构建机运行 `python3 builds/write-release-metadata.py --root /root/Downloads/20261120 --metadata-dir extra --architecture arm64 --revision <完整SHA>`。逐项核对正式构建清单、镜像 ID 和提交，核验 `extra/checksums.txt`、`extra/files-checksums.txt` 后再刻盘。运行文件与镜像均以相同批次交付。

## 现场执行

- [ ] 从光盘根目录运行 `bash dts-upgrade-lite.sh plan --target /data/dts-stack`，核对报告、现场项目名、实际 PG 挂载、磁盘空间及停机窗口。外部 PG、独立 WAL、外部表空间先制定单独备份方案。
- [ ] 镜像齐备并完成核验后执行 `bash dts-upgrade-lite.sh apply --target /data/dts-stack --yes`。默认在 `/data/dtsbackup/stack/YYYYMMDD/YYYYMMDD-HHMMSS/` 新建批次。先保存该 Compose 项目中正在运行、由现场 IMAGE_DTS_*、IMAGE_DBT、IMAGE_AIRFLOW、IMAGE_ADDAX 声明的镜像及服务对应关系；再停栈、冷备 PG、比对数据副本，之后加载新包。执行过程中保留报告及备份目录。
- [ ] 现场差异按下表处理。先备份再人工合并文件，另存人工修改前的副本；人工改动单独登记。保留站点域名、证书、密钥、数据库和业务数据。init.sh 仅更新文件。
- [ ] 1107 未安装数据服务时，合并现场所用 Compose 的 dts-dataservice 服务、admin 内部接口限制与令牌、platform 令牌、PG 环境变量、Addax 引用。生成现场专用的 PG 密码、dataservice→admin 和 dataservice→platform 令牌，核对双方取值；站点原有的过滤条件、代理路由和其他服务配置一并保留。为已有 PG 创建服务专用角色和数据库（已有库请核对归属）；PG 初始化脚本只在空库生效。用现场项目运行 Compose config 校验，按现场发布流程启动相关服务。
- [ ] 对照目标镜像 ID、健康接口、Airflow 调度和 dbt 实际运行结果验收；检查新数据服务数据库连接、外部应用接口、内部路由限制和产品共享。记录逐项处理结果。
- [ ] 如需回滚，使用同一光盘入口 `bash dts-upgrade-lite.sh rollback --target /data/dts-stack --backup-dir <本次完整批次路径>`。旧镜像由 rollback/ 按运行 ID 恢复到原有标签，Compose 和运行文件按备份记录恢复；手工合并项按现场登记复原。恢复 PG 需另加 `--restore-db`，这会覆盖升级后的数据。

## 逐文件核对

“自动更新”表示由脚本处理新增或变化的产品文件。“人工核对”表示新包原件已随盘，保留现场差异并逐项合并。常规 config/ 对比未发现运行文件变化。客户生成的 DAG、模型及现场凭据不在光盘增量中。

| 完成 | 现场路径 | 处理方式 |
| --- | --- | --- |
| [ ] | `bin/dts-dbt-diagnose.sh` | 自动更新 |
| [ ] | `bin/dts-upgrade-lite` | 自动更新 |
| [ ] | `bin/lib/dts-disc-backup.sh` | 自动更新 |
| [ ] | `bin/lib/dts-product-sharing.awk` | 自动更新 |
| [ ] | `bin/lib/dts-runtime-files.sh` | 自动更新 |
| [ ] | `docker-compose-app.yml` | 人工合并，仅处理现场实际使用的 Compose |
| [ ] | `docker-compose.legacy.yml` | 人工合并，仅处理现场实际使用的 Compose |
| [ ] | `imgversion.conf` | 自动更新，同时核对 .env 和 Compose 的镜像 |
| [ ] | `init.sh` | 自动更新，仅替换脚本 |
| [ ] | `services/dts-airflow/extra/dts_runtime/dbt_task_factory.py` | 自动更新 |
| [ ] | `services/dts-airflow/extra/dts_runtime/ingestion_operator.py` | 自动更新 |
| [ ] | `services/dts-dbt/dbt_model/models/ads/biz_ads_composite_derived_v2.sql` | 人工核对标准模型差异；已有差异留在报告 runtime-conflicts，新文件补入 |
| [ ] | `services/dts-dbt/dbt_model/models/ads/biz_ads_progress_derived_v2.sql` | 人工核对标准模型差异；已有差异留在报告 runtime-conflicts，新文件补入 |
| [ ] | `services/dts-dbt/dbt_model/models/ads/biz_ads_progress_kpi_v2.sql` | 人工核对标准模型差异；已有差异留在报告 runtime-conflicts，新文件补入 |
| [ ] | `services/dts-dbt/dbt_model/models/ads/biz_ads_quality_derived_v2.sql` | 人工核对标准模型差异；已有差异留在报告 runtime-conflicts，新文件补入 |
| [ ] | `services/dts-dbt/dbt_model/models/ads/biz_ads_quality_kpi_v2.sql` | 人工核对标准模型差异；已有差异留在报告 runtime-conflicts，新文件补入 |
| [ ] | `services/dts-dbt/dbt_model/models/ads/biz_ads_risk_kpi_v2.sql` | 人工核对标准模型差异；已有差异留在报告 runtime-conflicts，新文件补入 |
| [ ] | `services/dts-dbt/dbt_model/models/ads/biz_ads_tech_state_derived_v2.sql` | 人工核对标准模型差异；已有差异留在报告 runtime-conflicts，新文件补入 |
| [ ] | `services/dts-dbt/dbt_model/models/ads/biz_ads_tech_state_kpi_v2.sql` | 人工核对标准模型差异；已有差异留在报告 runtime-conflicts，新文件补入 |
| [ ] | `services/dts-dbt/dbt_model/models/dwd/dim_node_type_alias.sql` | 人工核对标准模型差异；已有差异留在报告 runtime-conflicts，新文件补入 |
| [ ] | `services/dts-dbt/dbt_model/models/dwd/dim_node_type_v2.sql` | 人工核对标准模型差异；已有差异留在报告 runtime-conflicts，新文件补入 |
| [ ] | `services/dts-dbt/dbt_model/models/dws/biz_dws_progress_monthly_v2.sql` | 人工核对标准模型差异；已有差异留在报告 runtime-conflicts，新文件补入 |
| [ ] | `services/dts-dbt/dbt_model/models/dws/biz_dws_quality_monthly_v2.sql` | 人工核对标准模型差异；已有差异留在报告 runtime-conflicts，新文件补入 |
| [ ] | `services/dts-dbt/dbt_model/models/dws/biz_dws_risk_monthly_v2.sql` | 人工核对标准模型差异；已有差异留在报告 runtime-conflicts，新文件补入 |
| [ ] | `services/dts-dbt/dbt_model/models/dws/biz_dws_tech_state_monthly_v2.sql` | 人工核对标准模型差异；已有差异留在报告 runtime-conflicts，新文件补入 |
| [ ] | `services/dts-dbt/dbt_model/models/pm_schema_v2.yml` | 人工核对标准模型差异；已有差异留在报告 runtime-conflicts，新文件补入 |
| [ ] | `services/dts-dbt/macros/dts_data_run.sql` | 自动更新 |
| [ ] | `services/dts-dbt/macros/dts_schema_only.sql` | 自动更新 |
| [ ] | `services/dts-dbt/macros/dts_structure_create.sql` | 自动更新 |
| [ ] | `services/dts-dbt/macros/dts_unique_combination.sql` | 自动更新 |
| [ ] | `services/dts-dbt/macros/ensure_date_helpers.sql` | 自动更新 |
| [ ] | `services/dts-dbt/macros/nullif_placeholder.sql` | 自动更新 |
| [ ] | `services/dts-dbt/macros/parse_numeric_safe.sql` | 自动更新 |
| [ ] | `services/dts-dbt/run-model-build.sh` | 自动更新 |
| [ ] | `services/dts-dbt/run-with-plan.py` | 自动更新 |
