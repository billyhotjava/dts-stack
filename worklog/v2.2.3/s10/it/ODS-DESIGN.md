# ODS 结构模型与业务资产设计

范围为项目管理 13 张、财务 4 张 ODS，以及按业务组织的模型、数据、大屏和规划映射。专利静态样例保持一个维度，无新增 ODS。测试环境允许一次性补齐能力，不省略结构守卫。

## 模型与接入边界

```mermaid
flowchart LR
  A[ODS 结构 ZIP / SOURCE] --> B[SCHEMA_ONLY 建空表]
  B --> C[采集元数据 / 绑定已有模型表]
  D[CSV 或客户 Excel] --> C
  C --> E[追加写入 17 张 ODS]
  E --> F[下游 ZIP / 确认 source]
  F --> G[STG → DWD → DWS → ADS]
  G --> H[绑定数据库的大屏]
```

结构包没有上游 source 或模型依赖，只声明字段、主键、默认值及自增。ODS 的 id 是技术主键，业务列原样 text、可空；十个 `_dts_*` 字段用于接入追溯。金额、日期、布尔和业务分类继续由既有 STG/业务模型处理，财务元/万元不混换。

显式标记 dts_ods_landing=true 才启用新导入规则。DbtModelPackageConverter 保留原 custom materialization 配置，将规范模型的物化表示为 table，并补齐隐式 materialization 宏依赖闭包。ModelOdsStructureSupport 检查 SOURCE/ODS、无物理上游、字段一致性、自增键及受限默认值；ModelPackageCanonicalProjector 在既有 DBT 输入配置中设置 buildMode=SCHEMA_ONLY。既有共享 SCHEMA_ONLY 支持和接入链路继续使用。仅显式标记且完整结构校验通过的 ODS 包可豁免单一 MISSING_SOURCE 分类错误；缺少粒度等其他错误仍阻断，普通模型不豁免来源要求。

首次构建由随包 dts_schema_only 宏建表；重复构建检查实际字段集合、类型、可空性、主键、自增/default。兼容表通过只读 main statement 返回 dbt 回执并复用；不兼容抛出结构错误，禁止自动 DROP、TRUNCATE 或 ALTER 修复。普通未启用 reuse 的 schema-only 模型沿用“目标已存在则失败”的行为。

文件接入选择“已有模型表”：既有 ModelIngestionTargetService 验证模型版本及物理目标，ModelTargetGuard 核对真实结构和字段，TargetTableProvisioner 不做建表，AddaxJobService 保留显式写入列并禁止破坏性预处理。追加不自动去重；客户重复上传批次的处理属于接入安排。

## 规划与交付

目录业务包与平台数据域分开表达，6 个数据域共享全局定义；业务过程归属域，数据集市归属业务分类，主题归属集市。FACT/SUMMARY 绑定过程，APPLICATION 绑定集市及主题，DIMENSION 使用现有 DWD 兼容分层。清单仅是测试基线，平台配置尚未创建。

交付采用两步 ZIP：先无来源依赖的 ODS 结构包，再既有下游包。已有下游 ZIP 原样保留，避免重写匹配 manifest/catalog；新结构包由干净 Git 提交、固定 dbt 1.10.22 parse 生成真实 manifest。包携带宏、模型、字段契约、版本与源 SHA，不依赖现场联网或大模型。

升级涉及平台导入器及 dbt 宏，必须正式构建对应镜像；仅复制 ZIP 不能升级旧平台能力。目标环境既有类型不同的 ODS 应阻断并另行确认迁移或新测试 schema。回退旧平台前保留数据，禁止以删除 ODS 作为回滚步骤。

## 可执行验证与剩余验收

manage.py check 检查资产/规划/ODS 契约；Python 失败场景回归检查漂移和引用断裂；Java 单测检查新导入与既有包/接入兼容；S10OdsArchiveFixtureTest 将正式 ZIP 通过实际安全解包、预检和规范模型投影。

verify_ods_runtime.py 只在显式提供的测试 PostgreSQL 中创建 qa_s10_ods_* 随机 schema，结束后仅删除本次 schema。运行真实 dbt 建表、导入 CSV、重建指纹比对、下游 build、不兼容阻断，再由 business_assertions.py 独立计算选定结果。运行依赖 dbt-core 1.10.22、dbt-postgres 1.10.0、psycopg2、PyYAML，可使用与正式运行时相同的锁定依赖。

```sh
S10_ODS_QA_DSN='postgresql://USER:PASSWORD@HOST:PORT/TEST_DB' \
python3 -B worklog/v2.2.3/s10/it/verify_ods_runtime.py \
  --dbt /path/to/dbt --output /tmp/runtime-verification.json
```

连接信息仅从环境读取，不进入模型 ZIP/日志。临时 PostgreSQL 无 LLVM 时可设置 PGOPTIONS='-c jit=off'。开发实测不代替正式镜像在目标环境执行；部署后还需平台来源确认、文件接入、规划落库、全部指标及 Chrome 95 大屏验收。
