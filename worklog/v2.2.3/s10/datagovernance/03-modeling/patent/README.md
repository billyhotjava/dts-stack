# 专利模型

当前正式包：[patent-dbt-model-20261101-r3-integrated.zip](../../06-delivery/packages/patent/patent-dbt-model-20261101-r3-integrated.zip)（[SHA256](../../06-delivery/packages/patent/patent-dbt-model-20261101-r3-integrated.zip.sha256)、[构建证据](../../06-delivery/packages/patent/patent-integrated-build-evidence-20261101-r3.json)）。源码提交 5f61a71550933ff109f0814897a5b2652ced191a，正式 ARM64 工具镜像 dts-dbt:1.10.0 / postgres:17.6。

[models/current/](dbt/README.md) 是本次基于正式 Excel 的模型源码，含 7 个 SQL 节点、6 个可导入模型：SOURCE 1、DIMENSION 2、FACT 1、SUMMARY 1、APPLICATION 1，另有 1 个 STG 技术视图。原项目名和已有生命周期维度定义编码保持不变。

正式构建入口（仓库根目录）：

```sh
python3 -B worklog/v2.2.3/s10/_tools/datagovernance/generators/build_other_domain_packages.py \
  --domain patent --package-date 20261101 --evidence-dir <构建输出目录>
```

工作区必须干净且已提交。该入口委托本目录 `build_integrated_package.py`，读取已提交 `imgversion.conf` 的 IMAGE_DBT / IMAGE_POSTGRES，校验 ARM64 和镜像 ID，在 network-none 隔离 PostgreSQL 执行 parse、重复 build、ODS 重建、Excel 独立对账、重复接入、空表、无效日期/未知枚举和 docs generate，打包 manifest/catalog 与源码。包不含 profiles、凭据、外部依赖或在线补装步骤。

本轮已按用户要求移除旧 ZIP、旧校验和和旧构建证据，仅保留 r3 正式包；历史版本可从 Git 追溯。r3 补齐应用表的消费场景，保留原项目名、全部模型名称和维度定义编码。Excel 和 SQL 计算口径保持不变。
