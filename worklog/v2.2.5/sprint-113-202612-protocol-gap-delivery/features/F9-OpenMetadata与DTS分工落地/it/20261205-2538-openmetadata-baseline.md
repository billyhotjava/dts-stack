# 25.38 OpenMetadata 现场基线

核对日期为 2026-12-05，归属 `V225-F9/S1/T02`。现场远程构建目录工作区干净，分支为 `v2.2.5`，HEAD 为 `409761173`。运行的 `dts-platform` 和 `dts-platform-webapp` OCI 源码标签均为 `409761173effdc3786c8f4f6a9015543ad9df007`。本机 F9 初始实现 `c4f9a375e` 尚未部署到该环境。

| 核对项 | 现场结果 |
| --- | --- |
| 服务 | OpenMetadata Server 1.11.5 正在运行，内存约 1.286 GiB。Elasticsearch 8.11.4 正在运行，内存约 1.067 GiB。OM 初始化和采集容器均 `Exited (0)`。Airflow 的 Scheduler、Triggerer 和 Webserver 正在运行。 |
| 服务名与采集范围 | DTS 已配置服务名 `hive`，采集容器目标库配置为 `biadmin`。OM 自身库的数据库服务、数据库、模式和表记录数均为 0，当前没有可核对的服务类型和表采集范围。 |
| 采集流水线 | OM 自身库的采集流水线数为 0，当前无周期或有效执行可对账。采集容器保留日志为 `status=skipped`、`reason=dbt_artifacts_not_found`，退出码 0 对应跳过。 |
| dbt 结果 | OM 测试用例数 0，表对表关系中含字段血缘的记录 0，当前无可确认的 dbt 导入。 |
| DTS 连接 | `DTS_PLATFORM_OPENMETADATA_ENABLED=true`；`DTS_PLATFORM_OPENMETADATA_AUTH_TOKEN`、Airflow 的 `OPENMETADATA_AUTH_TOKEN` 和 OM 采集容器的 `OPENMETADATA_AUTH_TOKEN` 未注入。平台容器通过内部配置地址对服务、库、模式、表和采集流水线发起 GET，均返回 `401`。F9 新自动同步开关在现场版本尚未注入。 |
| DTS 缓存 | `om_asset_cache` 0、`om_column_cache` 0、已映射资产和未映射资产均为 0、`om_lineage_cache` 0，均无最近同步时间。`infra_catalog_sync_run` 无 `OPENMETADATA` 记录。 |
| 探查与字段血缘 | OM 的探查时间序列记录和 DTS 缓存的探查字段均为 0。没有可供抽查的五张已登记加工层表。 |

SQL 检查通过正式 PostgreSQL 17.6 容器执行。`dts_platform` 和 `openmetadata_db` 的会话均返回 `transaction_read_only=on`。分别对 `om_asset_cache`、`om_column_cache`、`catalog_asset_mapping`、`om_lineage_cache`、`infra_catalog_sync_run`，以及 `dbservice_entity`、`database_entity`、`database_schema_entity`、`table_entity`、`ingestion_pipeline_entity`、`entity_extension_time_series`、`entity_relationship` 和 `test_case` 做元数据计数。HTTP 只记录返回码，容器配置只记录有关变量的存在状态及与归属相关的非秘密值。

## 字段血缘对比可复用证据

| 本地交付物 | 实际检查 |
| --- | --- |
| `pjm-dbt-model-20261113-r8-integrated.zip` | SHA-256 为 `b481e1e8d98540ec9afa0c097ac44748931fd35c2774829ee64bd09c0de22150`。包内 manifest 含 73 个模型和 168 个 dbt 测试。带 manifest、catalog，缺同次运行的 `run_results.json`。适合作复杂样本。 |
| `procurement-dbt-model-20261202-r1-integrated.zip` | SHA-256 为 `c0e1b6e6b6e0b36acea382468c20a832297e4735f6995c6153d0f92945685ae6`。包内 manifest 含 12 个模型和 46 个 dbt 测试。带 manifest、catalog，缺同次运行的 `run_results.json`。适合作对照样本。 |

两份 ZIP 可提供模型标识、依赖及待抽查 SQL，`V225-F9/S4/T01` 的双侧提取和正确率计算仍需授权的隔离环境。先取得同时能完成 OM 结构采集与 DTS 读取的有效令牌和已登记服务，再选定同次 dbt 构建的 manifest 与 run results，核对 `metadata.invocation_id` 一致后执行对比。现场为零表时不计算两套解析的覆盖率，也无法判断是否值得接入。 [交付清单](../../../../../../docs/delivery-v2.2.5/09-project-delivery-manifest.md) · [dbt 结果采集约定](../../../../../../services/dts-openmetadata/ingestion/README.md)

## 对实施的影响

`S1/T02` 的只读核对已完成。`S1/T03` 的鉴权实证受有效令牌和正式部署约束。`S2/T04` 需要可运行的 OM 同步链路、有表的隔离数仓和审批角色。`S3/T01` 的探查范围和资源测量需要代表性测试表，`S3/T02` 的真实探查运行取决于鉴权与采集配置。`S4/T01` 可先准备本地样本清单，实际对比和接入决定取决于同次构建的双侧数据。
