# 财务一体化模型包

当前入口是 [finance-dbt-model-20261020-r2-integrated.zip](finance-dbt-model-20261020-r2-integrated.zip)，[SHA256](finance-dbt-model-20261020-r2-integrated.zip.sha256)、[完整源码](current/) 和 [正式构建证据](finance-integrated-build-evidence-20261020-r2.json) 位于本目录。源提交为 `bee8dacaa1631fd81229114afa49a85be199e870`。2026-10-20 r2 把全部 83 项 dbt 数据质量测试统一为 WARN（对齐 06patch），见 [降级记录](../../quality-warn-20261020/README.md)。同日复核未发现宏或依赖包问题，源码与 20261018 包一致，仅从同一提交重新生成；构建前读表核验仍有 3 项已知问题，见 [复核记录](../../macro-ownership-20261020/README.md)。

包内包含 4 张 SOURCE/ODS、4 个技术 STG、12 个 DWD、4 个 DWS、4 个 ADS，共 28 个 SQL 节点，其中 24 个可导入模型，无外部 source()。无需再导入独立 ODS ZIP，不携带现场数据域、集市、过程、主题和数据库 ID。

ODS 原始业务字段按文件接入默认 varchar(500) 落地，技术字段与程序定义一致，自动 id 为 bigint 自增主键。金额、年度和布尔继续由 STG 转换，业务计算与单位保持不变。使用 [58 行测试数据](../testdata/README.md) 已通过实际 JDBC/Addax 建表、dbt build、重复构建及 93 项业务对账，数据行保留。

构建入口为 `../../build_other_domain_packages.py --domain finance --package-date YYYYMMDD`，2026-10-20 一轮输出到 `builds/offline/model-packages/macro-ownership-20261020/`。ZIP 内含源码、宏、测试、manifest、catalog 和程序结构导出记录。`current/` 由正式 ZIP 按原字节展开，不手工修改。

旧 `finance-dbt-model-reverse-import.zip`、`ods/` 和 `dbt_model/` 保留为历史来源，不作为本次空库测试入口；旧 `ods_ddl/create_finance_tables.sql` 不执行。现场步骤见 [空库回归说明](../../ods-alignment-20261018/MANUAL-TEST.md)。
