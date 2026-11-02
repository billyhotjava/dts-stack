# S10 集成测试资产

按业务域存放 dbt 模型、导入用测试数据和大屏 JSON，是 S10 资产的唯一来源。原先的 `../v3`、`../v4`、`../202610` 以及过程记录、旧日期 ZIP、历史截图已于 2026-10-25 退役删除，需要时从 git 历史查找。

## 目录

```text
it/
├── pjm/        项目管理：models/ testdata/project-management/ screens/current/ screens/candidates/ planning/
├── eqp/        独立设备：models/ testdata/ screens/ planning/
├── finance/    财务（S10DC-195~198 重构中）：models/ testdata/ screens/ planning/
├── patent/     专利离线台账：models/ testdata/ screens/current/ planning/
├── demo/       设备驾驶舱五套配色示例，不是正式交付
├── planning/   数仓规划五类全局清单（包外建议）
└── *.py *.cjs  生成、打包、交付与校验脚本，test_*.py 是回归测试
```

## 当前交付

| 业务 | 模型 ZIP | SQL 节点 / 可导入模型 / ODS | 测试数据 | 大屏 |
|---|---|---|---|---|
| 项目管理 | [pjm-dbt-model-20261020-r2-integrated.zip](../../../../datagovernance/06-delivery/packages/pjm/pjm-dbt-model-20261020-r2-integrated.zip) | 73 / 53 / 10 | [10 份 Excel，155 行](../../../../datagovernance/02-ingestion/pjm) | [12 张当前屏](../../../../datagovernance/05-applications/pjm/current) + [2 张候选](../../../../datagovernance/05-applications/pjm/drafts) |
| 独立设备 | [eqp-dbt-model-20261026-integrated.zip](../../../../datagovernance/06-delivery/packages/eqp/eqp-dbt-model-20261026-integrated.zip) | 23 / 19 / 4 | [4 份 Excel，187 行](../../../../datagovernance/02-ingestion/eqp/README.md) | [设备跟踪](../../../../datagovernance/05-applications/eqp/current/gpmc-eqp-tracking-20261026-r3.json)、[设备风险](../../../../datagovernance/05-applications/eqp/current/gpmc-eqp-risk-20261026.json) |
| 财务 | [finance-dbt-model-20261026-integrated.zip](../../../../datagovernance/06-delivery/packages/finance/finance-dbt-model-20261026-integrated.zip) | 25 / 21 / 4 | [4 份 Excel，78 行](../../../../datagovernance/02-ingestion/finance/README.md) | [4 张 Jira 大屏](../../../../datagovernance/05-applications/finance/README.md) |
| 专利 | [patent-dbt-model-20261101-r3-integrated.zip](../../../../datagovernance/06-delivery/packages/patent/patent-dbt-model-20261101-r3-integrated.zip) | 7 / 6 / 1 | [正式 Excel，100 条](../../../../datagovernance/02-ingestion/patent/README.md) | [专利数据中心](../../../../datagovernance/05-applications/patent/current/s10-patent-overview.json) |

各域 `models/` 下还留有 5 个旧日期 ZIP（eqp 20261017/20261018/20261019、pjm 20261015/20261018）、已被替换的 eqp/finance r2 包和从退役的 v4 移来的 `pjm-dbt-model-v4.zip`、`finance-dbt-model-v4.zip`，它们是平台 Java 测试和 `test_package_inventory_*.py` 的固定输入；r2 包同样被 `ModelArchiveDeliveredPackagesTest` 按哈希引用，删除或替换前要先改测试。

PJM 及历史专利 20261020-r2 包来自提交 `bee8dacaa`；EQP 20261026 包来自 `1c2d2f171`（S10DC-191 加入设备风险台账）；财务 20261026 包来自 `820d3ff53`（Jira S10DC-195~198 重构）。全部 dbt 数据质量测试为 WARN（与 06patch 一致），ODS 结构检查和 SQL 错误仍会阻止构建。各包的源码快照在 `models/current/`，ZIP 与快照哈希见 [delivery-manifest.json](../../../../datagovernance/06-delivery/delivery-manifest.json)。财务的 06patch 版见 06patch 分支 `worklog/06patch/it/finance/`。

专利当前包来自 `5998ce981`，类型按原表四类保留，日期待核对项不自动修正，详见 [专利验证记录](../../../../datagovernance/06-delivery/acceptance/patent/VERIFICATION.md)。

## 大屏以 06patch 为准

现场导入的是 06patch 的大屏，升级后也保留这批。2026-10-26 起，项目管理 12 张、设备 2 张、财务 4 张大屏只在 06patch 的 `worklog/06patch/it/` 修改，本目录用 [sync_screens_from_06patch.py](../../generators/sync_screens_from_06patch.py) `--commit <06patch 提交>` 逐字节复制，来源和校验和记在 [screens-from-06patch.json](../../../../datagovernance/06-delivery/provenance/screens-from-06patch.json)。本次新增的专利大屏由 v2.2.3 的 patent/screens/ 独立维护，不在此前三类大屏的 06patch 同步清单中。这些同步文件保持 schema v1，本分支导入流程照常接受；检查脚本发现它们在这里被改动会报错。设备风险屏的生成脚本 `eqp/screens/build_risk_screen.py` 只作历史保留，不再用来写交付文件。

## 使用顺序

1. 导入对应业务的一体化 ZIP。每个包自带 ODS 结构模型，没有外部 `source()`，包之间互不依赖。
2. 构建 ODS（只建空表；重复构建只核对结构，不改列、不删数据），再按 Excel 列映射接入测试数据，然后构建下游模型。
3. 导入大屏，把 `{{DATABASE_ID}}` 绑定到实际查询数据库，密级和数据域按现场设置。

规划归属（数据域、集市、过程、主题）是 [planning](../../../../datagovernance/01-planning/README.md) 里的包外建议，dbt 模型不携带现场 ID。线上已有的 `model.pm_analytics_v3.*eqp*` 属于旧归属，迁移到 `eqp_analytics_v1` 需要单独预览，不自动删除旧节点。

## 生成与校验

| 文件 | 作用 |
|---|---|
| `manage.py sync` / `check` | sync：在 `it/` 里改了文件后运行，从财务 Excel 生成 CSV，重算 [manifest.json](../../legacy-inputs/catalog/manifest.json) 的哈希，重新生成规划映射和 ODS 结构。check：核对哈希、`dbt_model/` 与对应 ZIP 一致、CSV 与 Excel 一致、大屏引用的表都存在 |
| `ods_package.py build` | 生成各域 ODS 结构包，写 [ods-manifest.json](../../legacy-inputs/catalog/ods-manifest.json)、[ods-release.json](../../legacy-inputs/catalog/ods-release.json) |
| `pjm/models/build_integrated_package.py` | PJM、EQP 一体化包正式构建 |
| `build_other_domain_packages.py` | 财务、专利一体化包正式构建，`business_assertions.py` 做独立业务对账 |
| `refresh_integrated_inventory.py` | `refresh_contract()` 按 manifest 重算包清单，供 PJM/EQP 正式构建调用 |
| `deliver_model_packages.py` | 把一轮正式包登记到各域 `models/` 和 `delivery-manifest.json` |
| `check_content.py` / `check_screens.cjs` | 按 [content-index.json](../../../../datagovernance/06-delivery/content-index.json) 核对交付文件；用本分支前端的导入流程校验大屏 JSON，结果见 [VERIFICATION.md](VERIFICATION.md) |
| `file_ods_contract.py`、`platform_macros.py`、`quality_warn.py`、`domain_layout.py` | 接入契约、平台宏副本、测试降级、规划映射的辅助模块 |
| `verify_ods_runtime.py` | 隔离 PostgreSQL 上的 ODS 建表与构建核验 |

```sh
# 仓库根目录
python3 -B worklog/v2.2.3/s10/_tools/datagovernance/manage.py check
python3 -B -m unittest discover -s worklog/v2.2.3/s10/it -p 'test_*.py'
# 本目录
python3 -B check_content.py --origins
sha256sum -c CONTENT-SHA256SUMS
```

`manage.py` 需要 Python 3.8+（构建机自带的 python3 是 3.7，用 `dts-dbt` 镜像里的 Python 运行，命令见 VERIFICATION.md）。CSV、规划映射和 ODS 结构是生成文件，不要手改；其他文件改完后运行 sync 重新登记哈希。`check_content.py --origins` 按提交号从 git 历史读取来源，不受目录退役影响。打包入口只接受固定开发目录、v2.2.3 分支和干净的已提交工作区。

静态校验和隔离数据库测试不等同于现场页面验收。06patch 不支持新版 `dependsOn` 联动重置，切换部门后要重选职工。

专利新增资产以 content-index.json、delivery-manifest.json 及 patent/verify/ 的校验为准；manage.py 的原始包模型计数继续保留旧专利静态维度的历史回归口径，规划映射已包含当前 7 个节点。
