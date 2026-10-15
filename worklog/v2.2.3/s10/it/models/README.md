# 模型选择与口径

| 目录 | 选择的既有包 | 模型 / 来源 | 说明 |
|---|---|---|---|
| `pjm/` | [pjm-dbt-model-20261014.zip](pjm/pjm-dbt-model-20261014.zip) | 77 / 13 | 63 个项目管理模型 + 14 个设备采购模型，节点导入为长表，包含 `biz_dws_eqp_task_rollup` |
| `finance/` | [finance-dbt-model-reverse-import.zip](finance/finance-dbt-model-reverse-import.zip) | 24 / 4 | 4 STG 技术节点，20 个业务模型；排除 placeholder manifest |
| `patent/` | [patent-model-import-20260907.zip](patent/patent-model-import-20260907.zip) | 1 / 0 | 专利生命周期静态维度，保留原包原名 |

各目录的 `dbt_model/` 可直接检查 SQL、YAML、模型清单和契约。项目管理的 manifest/catalog 从所选 ZIP 解出，与 77 份 SQL 匹配，**不使用**旧源码目录中 76 节点的 target。补充的 ODS DDL 及打包脚本来自同一源码基线。财务 ZIP 与源码一致，包中没有旧 target；其导入器需解析 SQL/YAML。

包文件原样复制，没有重打包。包 SHA256 及所有解包文件的来源见上一级 [manifest.json](../manifest.json)。PJM 指标口径见 [metric-handbook.md](pjm/metric-handbook.md)、[metric-registry.json](pjm/metric-registry.json)，当前为 93 个稳定编码。包内早期 README 的 76 模型、77 指标等历史描述，以本次结构检查结果为准。

设备采购不另建模型项目。三个输入表为 `ods_eqp_project_info`、`ods_eqp_node_plan_import`、`ods_eqp_payment_plan`；宽表 `项目节点计划` 先经离线工具转换，不能映射到旧 `ods_eqp_node_plan`。

财务金额单位分开保留：年度基金、项目经费为万元；合同/个人辅助余额为元。CSV 提取不做金额换算。实际导入遵循目标环境的来源映射、规划、业务过程及主题域约束。

ODS 建表脚本只供隔离测试库人工审查后使用。财务 DDL 含 `DROP TABLE ... CASCADE`，不能在有客户数据的库中直接执行。本次没有执行 DDL、dbt build、模型导入或数据库写入。

重新生成模型包时，继续使用正式入口及干净的已提交 `v2.2.3` 工作区。项目打包脚本为 `pjm/dbt_model/scripts/build_import_zip.sh`；财务原始入口为 `../../v4/finance/build-deploy.sh`（相对本目录）。本目录的整理脚本只同步集成测试资产，不代替正式构建流程。
