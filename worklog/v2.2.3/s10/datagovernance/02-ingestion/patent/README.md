# 专利正式离线输入

输入为 [9259_专利测试数据_20260204.xlsx](9259_专利测试数据_20260204.xlsx)，使用 Sheet1 的 100 条记录、12 个字段，原文件不修改。Sheet2 无表头且只有日期列，不独立导入。

[excel-mapping.json](excel-mapping.json) 记录中文表头到 `ods_patent_register` 英文字段的对应关系，开启自动 ID，12 列业务数据按原始文本落地。日期、类型和状态处理放在 STG/DWD；没有把示例业务数据写进 SQL。

[ods_patent_register.csv](ods_patent_register.csv) 由正式 Sheet1 生成，保留原始字符串（包括日期、名称前的空格）。按表名命名的重复 Excel 已合并为正式原文件。接入时选择原文件并使用字段映射；CSV 仍保留原始字符串。

生成映射与模型声明：在仓库正式 dbt 工具镜像的 Python 环境运行 `../../../_tools/datagovernance/generators/patent/prepare_assets.py`。日期和枚举异常在模型中保留、提示；新增文件或列变更须重新检查映射和数据画像。
