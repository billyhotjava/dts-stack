# 财务模型

**当前交付（S10DC-195/196/197/198）**：[finance-dbt-model-20261026-integrated.zip](../../06-delivery/packages/finance/finance-dbt-model-20261026-integrated.zip)（[SHA256](../../06-delivery/packages/finance/finance-dbt-model-20261026-integrated.zip.sha256)、[正式构建证据](../../06-delivery/packages/finance/finance-integrated-build-evidence-20261026.json)、[源码快照](dbt/README.md)），源提交 `820d3ff53`。25 个 SQL 节点：4 张 ODS 结构、4 个技术 STG、6 个维度、4 个事实、5 个汇总、2 个应用，其中 21 个可导入；73 个数据测试全部为 WARN。

正式构建在一次性 PostgreSQL 17.6 上先执行接入程序（JDBC/Addax）导出的建表 SQL、接入 78 行，再用 dbt-core 1.10.22 构建两次（各 73 pass、26 success）、重跑 ODS、生成 docs/catalog，独立业务对账 161 项一致，ODS 数据保留。平台离线包检查（含构建前读表核验）21 个模型、0 错误、0 告警；编写约束见 [dbt_model/README.md](../../../_tools/datagovernance/legacy-inputs/finance/models/dbt_model/README.md)。

| 文件 | 说明 |
|---|---|
| [dbt_model/](../../../_tools/datagovernance/legacy-inputs/finance/models/dbt_model/README.md) | **模型源码**，口径、目录结构和导入说明（[reverse-modeling-import-guide.md](../../../_tools/datagovernance/legacy-inputs/finance/models/dbt_model/reverse-modeling-import-guide.md)）都在里面 |
| `build-deploy.sh` | 把 `dbt_model/` 打成 `finance-dbt-model-reverse-import.zip`，排除 target/logs/dbt_packages，并校验 21 个 SQL 模型 |
| `finance-dbt-model-reverse-import.zip` | 上面脚本的产物，是一体化包构建的输入，不要直接上传逆向建模（宏无法在只有源码时验证，会被阻断）；`../../manage.py check` 会核对它和 `dbt_model/` 逐文件一致 |
| `ods/` | 4 张 ODS 结构模型及 `finance-ods-model.zip`（源提交 `132307647`），由 `../../ods_package.py` 生成 |
| `integrated-model-semantics.json` | 17 个业务模型的导入语义 |
| `finance-dbt-model-v4.zip` | 重构前的源码 zip（原 `s10/v4/finance`），是平台 Java 测试 `DbtModelArchiveInspectServiceTest` 的固定输入，不要删除或导入 |
| `finance-dbt-model-20261020-r2-*` | 重构前的一体化包和构建证据，配旧数据，不再使用；`ModelArchiveDeliveredPackagesTest` 按哈希引用，保留 |

改模型后的步骤：

1. 改 `dbt_model/`，运行 `./build-deploy.sh` 重打 zip。
2. 运行 `../../manage.py sync`：从 `../testdata/*.xlsx` 生成 CSV，重算 `manifest.json`，并重新生成规划映射和 ODS 结构。
3. ODS 结构变了才需要：提交后运行 `../../ods_package.py build --package finance --dbt <dbt 1.10.22>`（PJM 的 ODS 包被 PJM 构建按哈希固定，不要一起重打），提交新 ZIP 并更新 `../../build_other_domain_packages.py` 里的哈希。
4. 在源码目录用 Maven 跑 `FileOdsContractTest`，导出与 HEAD 一致的接入契约；再运行 `../../build_other_domain_packages.py --domain finance --evidence-dir <输出目录> --package-date YYYYMMDD`，在隔离 PostgreSQL 上构建一体化包并做业务对账。
5. 用平台测试 `ModelPackageOfflineCheckProbe`（`-Dcheck.archives=<ZIP>`）做离线包检查，确认 0 错误。
6. 用 `../../deliver_model_packages.py --domain finance --source-dir <输出目录> --package-date YYYYMMDD` 登记到本目录，替换 `current/`，再更新 `../../content-index.json`。

一体化包自带 ODS 结构模型，没有外部 source()，不携带数据域、集市、过程、主题和数据库 ID。ODS 原始业务字段为 varchar(500)，金额、日期和布尔由模型转换。全部 dbt 数据质量测试为 WARN（对齐 06patch）。
