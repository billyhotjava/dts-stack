# 当前交付复核（2026-10-23）

## 2026-10-26 设备跟踪大屏 r2（S10DC-190 需求 2 与新布局）

- **新大屏** `eqp/screens/gpmc-eqp-tracking-20261026-r2.json`（39 个组件、15 条 SQL）替换同日 20261026 版，兼容路径同步。
  - 按客户草图重排：甘特横跨中部，三块分析面板移到底部一行；
  - 点“设备合同金额”弹出按设备层级缩进的合同金额明细；
  - 说明见 [eqp/screens/README.md](../../../../datagovernance/05-applications/eqp/README.md)。
- **弹窗明细 SQL**：在 84.99 和 25.38 的已构建设备数据上只读执行，不带筛选 20 行；按一级设备加责任单位筛选后，只剩命中设备和它们的上级。
- **正规化**：本分支 `normalizeScreenConfig` / `buildScreenPayload` 保留点击动作、容器归属和按变量显示规则，校验无错误、无告警。
- **校验**：
  - 前端大屏测试 6 项通过；
  - `manage.py check`、31 项回归测试、`check_screens.cjs`（25 张屏）、`check_content.py --origins`、`sha256sum -c` 通过。
- **未执行**：页面实际点击弹窗。要等前端重新构建部署，见下一步部署记录。

## 2026-10-26 设备风险大屏（S10DC-191）

第一版，用于和客户讨论。口径见 [eqp/models/risk/README.md](../../../../datagovernance/03-modeling/eqp/extensions/risk/README.md)，大屏说明见 [eqp/screens/README.md](../../../../datagovernance/05-applications/eqp/README.md)。

- **测试数据**：`eqp/testdata/build_risk_xlsx.py` 按客户模板的 12 列生成 36 条风险，人名写成王某某、李某。Excel 用中文表头，CSV 用 ODS 列名。`manage.py check` 核对 Excel 与 CSV 一致、两份副本一致。
- **源码与接入落地 SQL**：
  - 源码在提交 `0cbbf39b9`；
  - PJM/EQP ODS 结构包在提交 `1c2d2f171` 重建为 14 张表，sha256 `a8c926f3…`；
  - FileOdsContractTest 在 `1c2d2f171` 上 5 项通过，落地 SQL 覆盖 18 张表。
- **正式构建** `eqp-dbt-model-20261026-integrated.zip`，sha256 `4b06badc…`：
  - 23 个模型，其中 19 个可导入，ODS 4 张；
  - 两次 dbt build 各为 PASS 82 / WARN 3，3 个 WARN 是原有的设备数据告警；
  - 业务核对 675 项，包括 36 条风险的状态、逾期天数、一级设备和按月数量；
  - 平台 ModelPackageOfflineCheckProbe：19 个模型，0 错误，0 告警（r2 包的基准同样是 0 错误）。
  - 用 `deliver_model_packages.py --domain eqp` 登记；r2 包保留为测试的固定输入。
- **大屏** `eqp/screens/gpmc-eqp-risk-20261026.json` 由 `build_risk_screen.py` 生成，31 个组件、13 条 SQL：
  - 在隔离 PostgreSQL 上按交付包构建后，13 条 SQL 不带筛选、带筛选各执行一次，全部成功；
  - `check_screens.cjs` 25 张屏通过。
- **资产校验**：`manage.py check`、31 项回归测试、`check_content.py --origins`（81 个文件）、`sha256sum -c CONTENT-SHA256SUMS` 都通过。
- **未执行**：平台导入新包和大屏、真实页面验收。

## 2026-10-26 设备大屏优化（S10DC-190）

需求 1、3~9 已处理，逐条说明见 [eqp/screens/README.md](../../../../datagovernance/05-applications/eqp/README.md)；需求 2（合同金额树形明细）待客户确认。基建合同金额来自单独的 Excel，尚未接入，两张新金额卡暂时显示“暂无数据”。

- 前端（提交 `3a8c2bd21`）：
  - 甘特默认收起配置 `ganttDefaultCollapsed`；
  - 左侧表格低于 720 像素时收窄三列固定列；
  - 图例改“滞后”；
  - 设备弹窗去掉里程碑，累计延期改为延期时间：叶子设备取当前节点的延期天数，父设备取下级叶子的最大值；
  - 表格条件样式支持 `fontWeight`/`fontSize`。
  - 验证（node:22-alpine）：vitest project-cockpit 71 项通过（新增 6 项）；tableUtils `node:test` 16 项通过（esbuild 打包后运行）；`tsc --noEmit` 0 错误；改动文件的 biome 诊断与 HEAD 相同。
- 大屏：
  - `eqp/screens/gpmc-eqp-tracking-20261026.json`（30 个组件、14 条 SQL）替换 20261018 版，兼容路径 `pjm/screens/current/eqp/gpmc-eqp-tracking-1014.json` 同步；
  - 20261018 版原样移到 `demo/eqp/source/`，作为配色示例的生成输入；`build_theme_demos.py --check` 通过，五套示例未变。
- 资产校验全部通过：
  - `manage.py check`，263 项资产；
  - 31 项回归测试；
  - `check_screens.cjs`，24 张屏；
  - `check_content.py --origins`，77 个文件；
  - `sha256sum -c CONTENT-SHA256SUMS`。
- 未执行：正式应用构建、部署、平台导入、真实页面验收。

## 2026-10-26 财务一体化包（S10DC-195~198）

- 财务 ODS 包从 `132307647` 用 dbt-core 1.10.22 正式生成（`ods_package.py build --package finance`），PJM ODS 包不变。
- 第一次正式包（20261025，源 `f2a8c3cbf`）的平台离线包检查有 7 个 `MODELING_SOURCE_READ_SET_UNVERIFIABLE` 错误，平台不会构建这些模型，未交付；修复见 `820d3ff53`。
- `FileOdsContractTest` 在 `820d3ff53` 上 5 项通过，接入契约来源提交与 HEAD 一致。
- `build_other_domain_packages.py --domain finance --package-date 20261026` 从干净的 `820d3ff53` 构建：dbt 镜像 `sha256:a2406e76…`、PostgreSQL `sha256:fd0bfa08…`；两次 dbt build 各 73 pass / 26 success，ODS 重跑 5 success，docs generate 通过；业务对账 161 项。ZIP sha256 `59e04a8d…`，证据见 finance/models/finance-integrated-build-evidence-20261026.json。
- 平台 `ModelPackageOfflineCheckProbe` 检查该 ZIP：21 个模型，0 错误，0 告警。
- `deliver_model_packages.py --domain finance` 登记交付并替换 finance/models/current/；content-index.json 的财务部分改为新包、78 行 Excel 和 4 张 Jira 屏。CSV 比 Excel 多的预留空列由 check_content.py 的 `csvReservedEmpty` 核对。
- 未执行：平台导入新包和大屏、真实页面验收。


输入为 v2.2.3 已提交源码 `58ad8259e28a16a9d4f5c1631d8d878855df7bca`。模型 ZIP 沿用四份正式 20261020-r2 一体化包，与当前 delivery-manifest.json 的哈希一致；本次没有重新生成模型或构建应用镜像。

- 4 ZIP、17 份导入 Excel、364 行样例、24 张当前/候选/示例屏全部通过 content-index.json 覆盖范围内的来源、哈希、ZIP CRC、模型 ref 闭合、Excel/CSV、表头映射及引用表检查。
- 24 张屏按本分支 ScreensPage 实际导入顺序正规化后校验，全部通过，SQL、组件 ID 保留。源 JSON 为 v2；当前前端正规化器提交格式仍为 v1，后端支持 v2 并接受 v1，不能拿原始 JSON 直接套用前端提交格式检查。screens-verification.json 同时记录输入与正规化版本。
- 既有 `manage.py check --origins` 通过：261 个历史资产、93 个指标、17 张 ODS 的既有校验不变。
- 原有交付目录 31 项回归测试通过。使用已存在的 ARM64 `dts-dbt:1.11.2` 中 Python/PyYAML 环境；初次使用纯 Python 镜像缺少 PyYAML，修正测试工具环境后全量通过，没有改测试断言或在运行容器安装依赖。
- 财务新增 4 张示例为已提交 demo/ 文件的字节一致副本；既有 finance/verify 证据已在一次性数据库执行 44 条 SQL，Chrome 95 使用真实 SQL 结果绘制预览。本次不把该预览当成已登录平台的真实导入验收。

仓库根目录复核：

```sh
docker run --rm --network none --security-opt seccomp=unconfined \
  -e PYTHONDONTWRITEBYTECODE=1 -v "$PWD:$PWD" -w "$PWD" \
  --entrypoint python dts-dbt:1.11.2 -B worklog/v2.2.3/s10/_tools/datagovernance/validators/check_content.py --origins
docker run --rm --network none --security-opt seccomp=unconfined \
  -e PYTHONDONTWRITEBYTECODE=1 -v "$PWD:$PWD" -w "$PWD" \
  --entrypoint python dts-dbt:1.11.2 -B -m unittest discover -s worklog/v2.2.3/s10/it -p 'test_*.py'
docker run --rm --network none --security-opt seccomp=unconfined \
  -v "$PWD:$PWD" -w "$PWD" maven:3.9.9-eclipse-temurin-21 \
  /opt/prod/s10/v2.2.3/builds/offline/jira-20261021-tools/node-v22.18.0-linux-arm64/bin/node \
  worklog/v2.2.3/s10/_tools/datagovernance/validators/check_screens.cjs
```

Node/TypeScript 只用于构建机离线检查。GitNexus 检查范围仅新增的交付校验脚本，自身调用为 LOW，不触及应用流程。

未执行：本次全部屏的真实平台导入、完整页面/参数/权限验收、正式应用构建和部署。已有模型执行和设备浏览器证据按其原日期与范围保留，不扩写为本次已完成的阶段。
