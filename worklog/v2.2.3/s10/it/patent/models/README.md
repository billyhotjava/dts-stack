# 专利模型

当前导入包：[patent-dbt-model-20261020-r2-integrated.zip](patent-dbt-model-20261020-r2-integrated.zip)（[SHA256](patent-dbt-model-20261020-r2-integrated.zip.sha256)、[正式构建证据](patent-integrated-build-evidence-20261020-r2.json)），源提交 `bee8dacaa1631fd81229114afa49a85be199e870`。

只有一个静态生命周期维度：无 source，无 ODS 结构包，无文件接入。5 项 dbt 测试为 WARN（对齐 06patch），不携带宏，不声明 dbt 依赖包。规划归属 PATENT/DWD，尚未在当前目标环境重新导入验收。

[patent-model-import-20260907.zip](patent-model-import-20260907.zip) 和 `dbt_model/` 是原始来源，是正式构建脚本的输入，不直接导入。
