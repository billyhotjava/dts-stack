# PostgreSQL 到达梦的结果同步方案

**结论**　现有 `dts-addax:6.3.0` 的 PostgreSQL Reader 和通用 JDBC Writer 可以复用来搬运数据。首期用 `postgresqlreader → rdbmswriter` 把 PG 已完成的结果批次写入达梦暂存表，再由达梦本地事务更新正式表。DTS 已能生成这个方向的追加作业。交付环境的达梦驱动加载与实际读写仍需实库验证。

## 对接范围

PG 负责计算和提供固定批次。达梦保存正式结果。同步输入是可查询的 PG 表、视图或结果集，可以来自 SQL、脚本或任意计算任务。对接按源表、目标表和批次配置。

`PG 计算完成 → 确认结果批次 → Addax 追加到达梦暂存表 → 对账 → 达梦事务发布`

| 配置 | 首期约定 |
| --- | --- |
| 源端 | PG 连接、`schema.table`、批次筛选条件、按顺序列出的源字段。视图或查询结果也要能稳定读取同一批。 |
| 目标端 | 达梦连接、暂存表与正式表、按相同顺序列出的目标字段、业务键和明确的数据类型。表结构在任务运行前准备。 |
| 批次 | 上游任务提交后交出批次号、批次顺序和对账数据。批次确定后结果保持稳定，同一批次重跑读回同一份数据。 |
| 触发 | 联调用手动触发。正式任务在 PG 该批结果提交后触发，沿既有 Airflow 编排衔接搬运和发布。 |

对于会被后续任务覆盖的 PG 结果表，在计算完成时先固定本批结果。并行读取前也需要这一条件，PG 多连接要共享同一数据库快照须显式传递快照。首期固定批次后单通道验证，再按实际数据量测并行。 [PostgreSQL 快照说明](https://www.postgresql.org/docs/17/sql-set-transaction.html)

## 现有 Addax 可以直接用到哪一步

| 能力 | 核对结果 |
| --- | --- |
| 读 PG、写达梦 | 现有镜像固定 Addax `6.3.0`。DTS 能将达梦目标解析成 `rdbmswriter`，通过 `jdbc:dm:` 推断 `dm.jdbc.driver.DmDriver`。PG 源用 `postgresqlreader`。显式配置两端字段顺序。 [镜像声明](../../../../../../imgversion.conf#L56) · [达梦写入路由](../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/AddaxJobService.java#L2746) · [JDBC 配置处理](../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/AddaxJdbcConfigNormalizer.java#L41) |
| 加载达梦 JDBC | 当前 Compose 的 `ADDAX_DRIVER_DIR` 指向 `${STACK_ROOT}/services/dts-platform/drivers`，默认引用 `DmJdbcDriver11.jar`。本机已确认仓库中的 JAR 包含达梦驱动类。Airflow 会把存在的 JAR 只读挂入 `rdbmswriter/libs`，联调需核对交付包、实际挂载及现场达梦版本。 [Compose](../../../../../../docker-compose-app.yml#L247) · [Airflow 驱动挂载](../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/AirflowDagService.java#L806) |
| 追加写入 | `rdbmswriter` 生成 `INSERT`，以 JDBC 批次提交。作业中途失败时，暂存表可能保留已写入的部分行，因此须做批次对账和失败重跑处理。 [Addax 6.3.0 Writer](https://github.com/wgzhao/Addax/blob/6.3.0/plugin/writer/rdbmswriter/src/main/java/com/wgzhao/addax/plugin/writer/rdbmswriter/RdbmsWriter.java#L53-L70) · [Addax 批处理实现](https://github.com/wgzhao/Addax/blob/6.3.0/lib/addax-rdbms/src/main/java/com/wgzhao/addax/rdbms/writer/CommonRdbmsWriter.java#L590-L679) |
| 全量覆盖和增量更新 | DTS 现有安全 `full_refresh` 和增量回看 `UPSERT` 实现都限定 PG 写入器。达梦正式表的全量替换和增量合并由达梦侧的发布步骤负责。 [全量刷新限制](../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/AddaxJobService.java#L3736) · [增量回看限制](../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/IncrementalReplayPolicy.java#L148) |
| DTS 入湖向导 | 当前入口默认沿受管入湖建表和补技术列。验证优先用原生 Addax 任务 JSON 和预建达梦暂存表。复用 DTS 入湖入口时，应验证显式选择达梦连接、关闭 `autoCreateTables` 后的纯追加路径。 [目标表准备逻辑](../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/TargetTableProvisioner.java#L112) |
| 多表搬运 | 一对源表和目标表使用一个 Addax 作业。Addax 6.3.0 会转换 DTS 生成的旧版数组结构，但单个 `job.content` 数组有多项时仅执行第一项。多张结果表由 Airflow 分别执行并逐表对账。 [Addax 6.3.0 配置解析](https://github.com/wgzhao/Addax/blob/6.3.0/core/src/main/java/com/wgzhao/addax/core/util/ConfigParser.java#L115-L155) |

## 联调作业配置

下面是单表、单批作业的原生 JSON 示例。先准备 PG 的 `work.export_result` 与达梦的 `DTS_STG.PG_RESULT`，用现场地址和受控凭据生成执行配置。示例中的批次 `42` 由调度运行时填入，目标只有暂存表。Addax 6.3.0 Writer 源码从 `writer.parameter.driver` 读取驱动类，模板在该位置显式配置。 [PostgreSQL Reader](https://addax.wgzhao.com/6.3.0/reader/postgresqlreader) · [Writer 驱动读取代码](https://github.com/wgzhao/Addax/blob/6.3.0/plugin/writer/rdbmswriter/src/main/java/com/wgzhao/addax/plugin/writer/rdbmswriter/RdbmsWriter.java#L53-L70)

```json
{
  "job": {
    "setting": {
      "speed": { "channel": 1 },
      "errorLimit": { "record": 0 }
    },
    "content": {
      "reader": {
        "name": "postgresqlreader",
        "parameter": {
          "username": "<PG_READ_USER>",
          "password": "<PG_READ_SECRET>",
          "column": ["batch_id", "result_id", "amount"],
          "where": "batch_id = 42",
          "connection": {
            "jdbcUrl": "jdbc:postgresql://pg.example:5432/compute",
            "table": ["work.export_result"]
          }
        }
      },
      "writer": {
        "name": "rdbmswriter",
        "parameter": {
          "driver": "dm.jdbc.driver.DmDriver",
          "username": "<DM_STAGE_USER>",
          "password": "<DM_STAGE_SECRET>",
          "column": ["BATCH_ID", "RESULT_ID", "AMOUNT"],
          "connection": {
            "jdbcUrl": "jdbc:dm://dm.example:5236",
            "table": ["DTS_STG.PG_RESULT"]
          }
        }
      }
    }
  }
}
```

在联调环境的正式镜像内把作业文件路径传给 `/opt/addax/bin/addax.sh`。手动执行时，沿用与正式任务一致的达梦驱动只读挂载。 [DTS 的 Addax 调用方式](../../../../../../services/dts-airflow/runner/src/main/java/com/yuzhi/dts/addax/AddaxEnvRunner.java#L247)

PG 账号只读计算结果。Addax 的达梦账号拥有暂存表的查询和插入权限，清理批次和更新正式表由发布账号执行。用查询结果作源时，在 `connection` 中用包含一条 SQL 的 `querySql` 数组替代 `table`，由 SQL 自身指定列序和批次过滤。首期映射优先选整数键、明确精度和小数位的 `DECIMAL`、中文字符串、日期。实际结果中如有 `timestamptz`、UUID、布尔、JSONB、数组或大字段，逐项定义映射并验收毫秒或微秒精度、时区、空串和 `NULL`。目标定义以现场达梦版本、字符集和兼容模式为准。 [Addax 查询配置实现](https://github.com/wgzhao/Addax/blob/6.3.0/lib/addax-rdbms/src/main/java/com/wgzhao/addax/rdbms/reader/util/OriginalConfPretreatmentUtil.java#L290-L333) · [达梦迁移类型映射](https://eco.dameng.com/document/dm/zh-cn/pm/default_mapping_relationships.html#11-postgresqldm)

对超出 `BIGINT` 范围的 `DECIMAL(p,0)` 单列验收。Addax 通用写入器在目标 JDBC 报告小数位为零时，非字符串输入经 `setLong` 绑定。此类列可用 PG 查询显式转成文本，使写入器走 `BigDecimal` 绑定，再在达梦逐值对账。 [Addax 数值绑定实现](https://github.com/wgzhao/Addax/blob/6.3.0/lib/addax-rdbms/src/main/java/com/wgzhao/addax/rdbms/writer/CommonRdbmsWriter.java#L801-L812)

## 发布和重跑

1. **搬运**。Airflow 收到已完成的 PG 批次后，用 Addax 追加到暂存表。暂存表按 `(BATCH_ID, RESULT_ID)` 区分记录。失败重跑前确认旧执行已结束，仅清理同一批次的暂存行，从原批次重新搬运。
2. **对账**。检查 Addax 成功且脏数据为零，再按批次核对行数、业务键和关键值汇总。零行可作为一份明确确认过的空结果发布。对账失败时保留上一版正式数据，并记录失败原因。
3. **发布**。首期以体量可控的单表全量快照为主。对同一正式目标串行执行，在达梦事务内锁定目标的发布记录并核对回执。已发布的本批直接返回，早于当前结果的批次停止发布。本地事务内完成 `DELETE`、`INSERT … SELECT … WHERE BATCH_ID = ?` 和写入发布回执后一起提交。发布事务中的失败回滚，提交响应丢失时先按回执确认结果。正式表预建，达梦 `TRUNCATE` 会立即提交且无法回滚。 [达梦表管理手册](https://eco.dameng.com/document/dm/zh-cn/pm/management-table.html)
4. **按规模扩展**。全量替换的耗时、锁等待或日志量超过实测预算时，再选择按活动批次切换，或按稳定业务键 `MERGE INTO`。使用增量时同时约定删除标记、乱序处理以及水位在达梦发布成功后推进。 [达梦 DML 手册](https://eco.dameng.com/document/dm/zh-cn/pm/insertion-deletion-modification.html)

## 验证与验收

- **本机配置检查已完成**。基于 `v2.2.5 @ 17a496f80`，运行 `AddaxJdbcConfigNormalizerTest` 与 `AddaxJobServiceTest` 共 60 项，通过。另用现行作业生成器和模拟连接生成 PG → 达梦追加配置，核对批次条件、插件、达梦连接参数和目标列，并验证达梦 `full_refresh` 被拒绝。检查覆盖作业生成和模式判断。
- **达梦实库联调待执行**。本机未发现正式 `dts-addax:6.3.0` 镜像及达梦实例。实库用正式镜像、授权驱动、预建暂存表和正式表，先做一批成功写入和逐字段对账，再验证写入中断、脏数据、失败重跑、正式表更新中断回滚以及提交后断线查回执。记录实际达梦和 JDBC 版本、镜像 ID、批次号、行数、关键值和耗时。
- **上线前定容量**。用代表性全量和日常批次测数据量、同步时长、达梦事务耗时和在线查询表现，再定通道数、超时和保留周期。任务成功以达梦正式结果和发布回执为准。
