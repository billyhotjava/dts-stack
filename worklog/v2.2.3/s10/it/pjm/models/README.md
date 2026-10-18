# PJM 模型

## 当前文件入口

- [正式模型 ZIP](pjm-dbt-model-20261018-integrated.zip) / [SHA256](pjm-dbt-model-20261018-integrated.zip.sha256)。
- [当前源码](current/)：从上述 ZIP 按原字节展开，含模型 SQL/YAML、宏、测试及包声明；构建元数据在 ZIP 的 target/ 内。
- [正式构建证据](pjm-integrated-build-evidence-20261018.json)：源提交 `2fc320dbd92ac69a9485a0f76f14c89b77e82f7c`，真实 dbt parse/build/docs 及隔离数据库结果。

`current/` 是已构建交付物的源码快照，供查阅与比对。后续修复仍进入既有构建入口及其来源，提交后重新正式构建并同步 ZIP、快照和 `../../delivery-manifest.json`；不手工改快照或原 ZIP。当前交付不包含现场模型迁移或大屏发布。

当前交付入口为 **pjm-dbt-model-20261018-integrated.zip**：73 个 SQL 节点，其中 53 个可导入模型、10 张 SOURCE/ODS、20 个技术节点。PJM 不再包含设备任务、节点和付款链路；设备模型通过 [独立 EQP 包](../../eqp/models/README.md) 交付。

新包 dbt 项目继续使用 `pm_analytics_v3`，保留非设备模型的 unique_id、字段、计算和指标编码。包内不设置数据域、集市、业务过程或主题归属；规划建议见 [planning](../planning/asset-map.json)。原 93 项指标中，77 项留在 PJM，16 项设备指标随 EQP 包交付。

正式入口为本目录 `build_integrated_package.py --domain all`，输出到 `builds/offline/model-packages/file-ods-alignment-20261018/`。从干净、已提交的 v2.2.3 源码运行，真实 dbt parse/build/docs 后才生成 ZIP。

`dbt_model/`、`ods/` 以及 20261014/20261015 ZIP 是不可改写的历史合包来源和回归样例，仍可看到设备文件；它们不代表当前项目边界。新交付内容以 20261018 独立包及其构建清单为准。

项目预算已执行口径保持“预付 + 账面成本 + 应付”。ODS 业务字段保留原始文本，日期、金额、布尔继续由 STG 转换；结构不兼容时阻断，不自动改列或清空数据。

2026-10-18 已按真实 JDBC 和 Addax 建表结果重新生成，先接入样例再构建及重复构建均通过；完整步骤见 [空库回归说明](../../ods-alignment-20261018/MANUAL-TEST.md)。现场仍需部署修复后的程序镜像。
