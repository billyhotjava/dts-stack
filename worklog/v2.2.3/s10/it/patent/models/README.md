# 专利模型

[patent-model-import-20260907.zip](patent-model-import-20260907.zip) 与 dbt_model/ 保留单个静态生命周期维度。无 source，无新增 ODS 结构包，无文件加载。规划归属 PATENT/DWD，尚未在当前目标环境重新导入验收。

当前导入测试包为 [patent-dbt-model-20261020-r2-integrated.zip](patent-dbt-model-20261020-r2-integrated.zip)（[SHA256](patent-dbt-model-20261020-r2-integrated.zip.sha256)、[正式构建证据](patent-integrated-build-evidence-20261020-r2.json)），源提交 `bee8dacaa1631fd81229114afa49a85be199e870`。r2 把 5 项 dbt 测试统一为 WARN（对齐 06patch），模型内容与 20261015 包一致，不携带宏，不声明 dbt 依赖包；2026-10-20 与其他三个数据域从同一提交重新生成，见 [复核记录](../../macro-ownership-20261020/README.md)。
