# PJM 模型

- [pjm-dbt-model-20261020-r2-integrated.zip](../../06-delivery/packages/pjm/pjm-dbt-model-20261020-r2-integrated.zip) / [SHA256](../../06-delivery/packages/pjm/pjm-dbt-model-20261020-r2-integrated.zip.sha256)
- [当前源码](dbt/README.md)：从 ZIP 按原字节展开，构建元数据留在 ZIP 的 target/ 内。
- [正式构建证据](../../06-delivery/packages/pjm/pjm-integrated-build-evidence-20261020-r2.json)：源提交 `bee8dacaa1631fd81229114afa49a85be199e870`，真实 dbt parse/build/docs 及隔离数据库结果。

73 个 SQL 节点：53 个可导入模型、10 张 SOURCE/ODS、20 个技术节点。dbt 项目沿用 `pm_analytics_v3`，保留非设备模型的 unique_id、字段、计算和指标编码；原 93 项指标中 77 项留在 PJM，16 项设备指标随 [EQP 包](../eqp/README.md) 交付。包内不设置数据域、集市、业务过程或主题，规划建议见 [planning](../../01-planning/pjm/asset-map.json)。

- 项目预算已执行口径为“预付 + 账面成本 + 应付”。
- ODS 业务字段保留原始文本，日期、金额、布尔由 STG 转换；结构不兼容时阻断，不自动改列或清空数据。
- 全部 dbt 数据质量测试为 WARN（对齐 06patch）。业务宏 `pjm_parse_date` 带业务前缀，随包平台宏与平台逐字节一致，不声明 dbt 依赖包。

正式构建：本目录 `build_integrated_package.py --domain all --package-date YYYYMMDD`，从干净、已提交的 v2.2.3 源码运行；再用 `../../deliver_model_packages.py` 登记。

其他文件：

- `dbt_model/`、`pjm-dbt-model-20261014.zip`：历史合包来源，是构建脚本的输入，仍含设备文件，不代表当前边界，不要直接导入。
- `pjm-dbt-model-20261015-integrated.zip`、`pjm-dbt-model-20261018-integrated.zip`：平台 Java 测试（`S10UnboundIntegratedImportTest`、`S10IntegratedArchiveImportTest`）和 `../../test_package_inventory_*.py` 的固定输入，不是当前交付，不要删除或导入。
- `pjm-dbt-model-v4.zip`：原 `s10/v4/pjm/pjm-dbt-model.zip`，平台 7 个导入/检查类 Java 测试的固定输入，不是当前交付。
- `ods/`：PJM ODS 结构包，由 `../../ods_package.py` 生成。
- [metric-registry.json](../../../_tools/datagovernance/legacy-inputs/pjm/models/metric-registry.json)、[metric-handbook.md](../../../_tools/datagovernance/legacy-inputs/pjm/models/metric-handbook.md)：指标定义。
