# 财务模型

> **2026-10-25 重构进行中（S10DC-195/196/197/198）**：[dbt_model/](dbt_model/README.md) 已改为 21 个模型（17 个可导入业务模型），配套 4 张新 ODS 结构；测试数据改为 78 行。新一体化包要在提交后由正式构建入口生成。下面的 20261020-r2 包是重构前的版本，和新的测试数据、大屏不配套，不要再拿来做新大屏验收。

| 文件 | 说明 |
|---|---|
| [dbt_model/](dbt_model/README.md) | **模型源码**，口径、目录结构和导入说明（[reverse-modeling-import-guide.md](dbt_model/reverse-modeling-import-guide.md)）都在里面 |
| `build-deploy.sh` | 把 `dbt_model/` 打成 `finance-dbt-model-reverse-import.zip`，排除 target/logs/dbt_packages，并校验 21 个 SQL 模型 |
| `finance-dbt-model-reverse-import.zip` | 上面脚本的产物，是一体化包构建的输入，不要直接上传逆向建模（宏无法在只有源码时验证，会被阻断）；`../../manage.py check` 会核对它和 `dbt_model/` 逐文件一致 |
| `ods/` | 4 张 ODS 结构模型及 `finance-ods-model.zip`，由 `../../ods_package.py` 生成 |
| `integrated-model-semantics.json` | 17 个业务模型的导入语义 |
| `finance-dbt-model-v4.zip` | 重构前的源码 zip（原 `s10/v4/finance`），是平台 Java 测试 `DbtModelArchiveInspectServiceTest` 的固定输入，不要删除或导入 |
| `finance-dbt-model-20261020-r2-*` / `current/` | 重构前的一体化包、构建证据和源码快照，等新包交付后替换 |

改模型后的步骤：

1. 改 `dbt_model/`，运行 `./build-deploy.sh` 重打 zip。
2. 运行 `../../manage.py sync`：从 `../testdata/*.xlsx` 生成 CSV，重算 `manifest.json`，并重新生成规划映射和 ODS 结构。
3. 提交后运行 `../../ods_package.py build`，再运行 `../../build_other_domain_packages.py --domain finance --package-date YYYYMMDD`，在隔离 PostgreSQL 上构建一体化包并做业务对账。
4. 用 `../../deliver_model_packages.py` 登记到本目录，替换 `current/`。

一体化包自带 ODS 结构模型，没有外部 source()，不携带数据域、集市、过程、主题和数据库 ID。ODS 原始业务字段为 varchar(500)，金额、日期和布尔由模型转换。全部 dbt 数据质量测试为 WARN（对齐 06patch）。
