# 财务模型

先导入 ods/finance-ods-model.zip 并构建 4 张 ODS，接入文件后，再使用 [finance-dbt-model-reverse-import.zip](finance-dbt-model-reverse-import.zip)。ODS ZIP 由根目录 ods_package.py build 正式生成，其 sourceCommit 和 SHA256 记录于 ../../ods-release.json。

既有财务包包含 4 STG、12 DWD、4 DWS、4 ADS，共 24 节点、4 外部 source；SHA256 保持 745fef27442d95960c6d5df4b7084ed0d20746c2a3e29a29253bc83e2e357b9f。该包与 dbt_model/ 源码一致，排除旧 placeholder target。导入器解析包内 SQL/YAML，需确认来源、业务过程、集市和主题域。

ODS 业务字段使用文本，既有 STG 显式转换数值、年度和布尔。年度基金/项目经费单位万元；合同及个人辅助余额单位元，不在接入或目录同步中换算。

旧 ods_ddl/create_finance_tables.sql 含 DROP TABLE CASCADE，保留仅供追溯，本流程不执行。使用新增结构包建表及“已有模型表”接入。
