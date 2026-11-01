# 专利模型

当前正式包：[patent-dbt-model-20261101-r2-integrated.zip](patent-dbt-model-20261101-r2-integrated.zip)（[SHA256](patent-dbt-model-20261101-r2-integrated.zip.sha256)、[构建证据](patent-integrated-build-evidence-20261101-r2.json)）。源码提交 5998ce9811cff556c9862659682b0c8e54b3ddaa，正式 ARM64 工具镜像 dts-dbt:1.10.0 / postgres:17.6。

[models/current/](current/) 是本次基于正式 Excel 的模型源码，含 7 个 SQL 节点、6 个可导入模型：SOURCE 1、DIMENSION 2、FACT 1、SUMMARY 1、APPLICATION 1，另有 1 个 STG 技术视图。原项目名和已有生命周期维度定义编码保持不变。

正式构建入口（仓库根目录）：

```sh
python3 -B worklog/v2.2.3/s10/it/build_other_domain_packages.py \
  --domain patent --package-date 20261101 --evidence-dir <构建输出目录>
```

工作区必须干净且已提交。该入口委托本目录 `build_integrated_package.py`，读取已提交 `imgversion.conf` 的 IMAGE_DBT / IMAGE_POSTGRES，校验 ARM64 和镜像 ID，在 network-none 隔离 PostgreSQL 执行 parse、重复 build、ODS 重建、Excel 独立对账、重复接入、空表、无效日期/未知枚举和 docs generate，打包 manifest/catalog 与源码。包不含 profiles、凭据、外部依赖或在线补装步骤。

[20261020-r2 包](patent-dbt-model-20261020-r2-integrated.zip)、20260907 原始包及 `dbt_model/` 保留为历史测试输入，不覆盖、不重写。新的正式 ZIP、源码 SHA、镜像 ID 及校验和以构建证据和交付清单为准；当前源码测试结果见 [验证记录](../verify/VERIFICATION.md)。
