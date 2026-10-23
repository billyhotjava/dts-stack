# S10 按业务组织的集成测试资产

## 2026-10-23 当前交付复核

| 业务 | 模型 ZIP | ZIP 内 SQL 数 | 导入 Excel / 行数 | 大屏入口 |
|---|---|---:|---:|---|
| 项目管理 | [PJM 一体化 ZIP](pjm/models/pjm-dbt-model-20261020-r2-integrated.zip) | 73 | [10 份 / 155 行](pjm/testdata/project-management/) | [12 张当前屏](pjm/screens/current/project-management/) + [2 张候选](pjm/screens/candidates/) |
| 独立设备 | [EQP 一体化 ZIP](eqp/models/eqp-dbt-model-20261020-r2-integrated.zip) | 17 | [3 份 / 151 行](eqp/testdata/) | [1 张当前屏](eqp/screens/gpmc-eqp-tracking-20261018.json) + [5 张配色示例](demo/eqp/) |
| 财务 | [财务一体化 ZIP](finance/models/finance-dbt-model-20261020-r2-integrated.zip) | 28 | [4 份 / 58 行](finance/testdata/) | [4 张首版示例](finance/screens/README.md) |
| 专利静态维度 | [专利 ZIP](patent/models/patent-dbt-model-20261020-r2-integrated.zip) | 1 | 无外部 ODS，静态 VALUES | 无业务大屏 |

本次确认 **4 个当前 ZIP、17 份导入 Excel、364 行样例、24 张当前/候选/示例大屏**。设备 Excel 已补到独立 `eqp/testdata/`，历史兼容目录继续保留相同字节；财务示例在 `finance/screens/examples/` 提供业务目录直接入口，与已提交 demo/ 原稿逐字节一致。ZIP 未改写，不需要因为目录整理而重新导入模型。13 张当前业务屏、2 张候选和9 张首版/配色示例分别列明状态，历史 JSON 不计入当前数量。

## 校验与使用边界

`content-index.json` 是本次当前文件入口：列出模型 ZIP、Excel、全部当前大屏及候选/示例的路径、SHA256、来源或转换记录；`content-verification.json` 记录 ZIP CRC、模型依赖闭合、Excel/CSV 逐值及表头映射、大屏引用表校验。`screens-verification.json` 使用本分支实际前端导入流程（正规化 → 构造提交 → 校验），不是自行实现的替代校验器。`CONTENT-SHA256SUMS` 可用于下载后复核。

```sh
python3 -B check_content.py --origins
node check_screens.cjs
sha256sum -c CONTENT-SHA256SUMS
```

在当前目录运行。Python 需要 3.7+；屏格式检查使用本分支前端的 TypeScript 依赖与 Node.js（可通过 `TYPESCRIPT_PATH` 指向已安装的离线工具）。鲲鹏旧系统的 Node 在工具容器运行，实际命令见 `VERIFICATION.md`。离线使用交付文件本身不需要 Node、Python 或联网安装依赖。

模型 ZIP 沿用已提交且验证过的对应版本原包，没有重新生成模型 SQL，也不包含应用镜像。先准备该版本 ODS、按 Excel 列映射接入样例并构建模型，再导入屏。每张屏中的 `{{DATABASE_ID}}` 必须绑定实际查询数据库；密级及数据域按现场实际设置。财务 Excel 保留客户中文表头，映射到 CSV 的英文 ODS 字段，逐列对应表见 `content-index.json` 的 `finance.excelColumnMappings`。资金与项目经费为万元，合同/个人余额为元。

静态校验和隔离数据库测试不等同于现场页面验收。本次没有部署应用、覆盖已有屏实例或修改业务数据库。财务四屏为首版示例，现场年度筛选、部门/职工筛选及权限仍需人工验收。06patch 不具备新版 `dependsOn` 联动重置能力，切换部门后请重选职工。

以下历史构建、部署与验证记录仍按原日期和范围解释，不能作为本次全部屏的现场验收结论。

以业务包组织模型交付。EQP 是与项目管理并列的独立设备领域，设备任务、节点和付款都归属 EQP；项目预算与财务包继续引用 FINANCE。新一体化包不在 dbt 模型中写入数据域、数据集市、业务过程或主题域，以下规划清单仅是包外映射建议。

## 当前可直接使用的交付文件

| 业务 | 当前模型 ZIP | 当前模型源码 | 当前大屏 |
|---|---|---|---|
| 项目管理 PJM | [pjm-dbt-model-20261020-r2-integrated.zip](pjm/models/pjm-dbt-model-20261020-r2-integrated.zip) | [pjm/models/current/](pjm/models/current/) | [项目管理大屏](pjm/screens/current/project-management/) |
| 独立设备 EQP | [eqp-dbt-model-20261020-r2-integrated.zip](eqp/models/eqp-dbt-model-20261020-r2-integrated.zip) | [eqp/models/current/](eqp/models/current/) | [gpmc-eqp-tracking-20261018.json](eqp/screens/gpmc-eqp-tracking-20261018.json) |
| 财务 Finance | [finance-dbt-model-20261020-r2-integrated.zip](finance/models/finance-dbt-model-20261020-r2-integrated.zip) | [finance/models/current/](finance/models/current/) | [4 张示例](finance/screens/README.md) |
| 专利样例 | [patent-dbt-model-20261020-r2-integrated.zip](patent/models/patent-dbt-model-20261020-r2-integrated.zip) | [patent/models/dbt_model/](patent/models/dbt_model/) | 暂无 |

四个 ZIP、各自的 `.sha256` 和带日期的正式构建证据均已放在对应 `models/` 目录。`current/` 是从正式 ZIP 按原字节展开的当前源码，供查看和比对；`target/manifest.json` 与 `target/catalog.json` 保留在 ZIP 内。统一文件清单及哈希见 [delivery-manifest.json](delivery-manifest.json)。设备屏在 `eqp/screens/` 提供直接入口，历史兼容路径继续保留相同内容。

2026-10-20 r2：对齐 06patch，四个包的全部 dbt 数据质量测试统一为 WARN，数据异常记录告警并继续构建，ODS 结构检查和 SQL 执行错误仍会阻止构建；模型 SQL 与宏不变，平台导入解析出的可导入模型与 20261020 包逐个一致。四个 r2 包从同一提交 `bee8dacaa` 正式生成，详见 [质量检查降级记录](quality-warn-20261020/README.md)。

同日较早的 20261020 包：按 dbt 运行时重构复核后，四个包从同一提交 `fd1f52f90` 重新正式生成：PJM 的业务宏 `parse_date_safe` 改名为 `pjm_parse_date`，EQP 去掉未使用的同名宏，财务与专利内容不变；随包平台宏与平台逐字节一致，不声明 dbt 依赖包。详见 [宏归属与依赖包复核](macro-ownership-20261020/README.md)。

2026-10-18 三个模型包来自已提交的修复源码 `2fc320dbd`，真实文件接入 DDL 先建表、样例接入、dbt 构建及重复构建均通过，详细状态见 [本次交付](ods-alignment-20261018/README.md) 和 [空库手测](ods-alignment-20261018/MANUAL-TEST.md)。历史设备页面验收记录如下，不能替代本次修复的空库验收；设备层级甘特首次修复为 `c01b0c4aa`，现已从 `287e2833b` 重新正式构建前端镜像并直接部署。此次按用户要求不制作升级包，构建身份及实际页面证据见下方部署验收记录。旧日期 ZIP 和 `pjm/models/dbt_model/` 仍作为历史来源与回归输入，不作为当前导入入口。

## 2026-10-17 设备层级甘特修复状态

设备大屏主线 JSON 已更新为按父设备编号展开的层级甘特，保留客户序号、无节点父级设备及筛选命中的祖先，可点击设备查看节点明细。业务归属为独立 EQP，当前入口在 eqp/screens/，历史兼容路径保留同一内容。入口见 [EQP](eqp/README.md) 和 [已部署页面验证记录](pjm/screens/evidence/eqp-gantt-deployed-20261017/deployment-verification.json)。

| 阶段 | 当前结果 |
|---|---|
| 源码与测试 | 34 项组件/时间轴/兼容测试、5 项既有甘特辅助测试、21 项资产回归通过；隔离数据库 528 项设备业务断言通过 |
| 正式构建与交付 | 源提交 `287e2833b` 的 ARM64 前端镜像已正式构建，27 项构建契约检查通过；按用户要求不制作升级包或镜像归档 |
| 容器部署 | 已通过 `/data/dts-stack` 既有 Compose 更新前端服务；其余 21 个容器及部署配置保持不变 |
| 真实平台页面验收 | 已部署完整前端在 Chromium 95 的 1366×768 和 390×844 下通过；真实 SQL 返回 20 台设备、89 行，五级层级、展开收起及节点明细正常 |

主线 JSON 的 12 处 `{{DATABASE_ID}}` 保留为跨环境模板参数，导入或更新现有屏时必须选定实际设备数据源。现场原屏的占位符配置未被覆盖；验收使用临时草稿连接实际设备数仓，验证后已归档。现场 ID 不写回通用模板。

```text
it/
├── planning/               数仓规划五类全局清单
├── pjm/
│   ├── models/             current/ + 20261018 ZIP；PJM 63 个下游 + 10 个 ODS；旧来源另保留
│   ├── testdata/           project-management/ 155 行；eqp/ 151 行
│   ├── screens/            current/ 13 主线；candidates/ 2 候选；prototypes/ 原型
│   └── planning/           资产到数据域、分层、过程、集市、主题的映射
├── eqp/                   models/current/ + ZIP；screens/ 当前设备屏；14 个下游 + 3 个 ODS
├── finance/
│   ├── models/             24 个下游模型；ods/ 为 4 个 ODS 结构模型
│   ├── testdata/           4 组 CSV/Excel，58 行
│   ├── screens/            examples/ 4 张财务首版示例，待现场验收
│   └── planning/
└── patent/
    ├── models/             1 个静态生命周期维度
    ├── testdata/           静态 VALUES，无文件接入
    ├── screens/            当前缺少大屏，说明占位
    └── planning/
```

| 业务包 | 入口 | 下游模型 / ODS 结构 | 测试行 | 大屏 JSON |
|---|---|---:|---:|---:|
| 项目管理 | [pjm](pjm/README.md) | 63 / 10 | 155 | 12 主线 + 2 候选 |
| 独立设备 | [eqp](eqp/README.md) | 14 / 3 | 151 | 1 个设备大屏 |
| 财务 | [finance](finance/README.md) | 24 / 4 | 58 | 4 张首版示例 |
| 专利样例 | [patent](patent/README.md) | 1 / 0 | SQL 静态值 | 0 |

合计 102 个既有 dbt 节点、17 个新增 SOURCE/ODS 结构节点，共 119 个 SQL 模型；其中包括技术节点，不能把这个数当成业务模型数。93 个既有指标按业务分为 PJM 77 项和 EQP 16 项，指标编码及计算口径不变。设备指标历史编码 pjm_eqp_* 仅作兼容标识，不表示仍隶属于项目管理。

## 使用顺序

1. 以独立的一体化包导入：`pjm-dbt-model-20261020-r2-integrated.zip`（73 节点、53 个可导入模型）和 `eqp-dbt-model-20261020-r2-integrated.zip`（17 节点、14 个可导入模型），两包各含自己的 ODS，无外部 source()，互不依赖。财务使用 `finance-dbt-model-20261020-r2-integrated.zip`（28 节点、24 个可导入模型），专利使用 `patent-dbt-model-20261020-r2-integrated.zip`（1 个静态维度，无文件接入 ODS）。
2. 操作者显式确认发布密级并生成预览。规划绑定在程序允许的草稿阶段是可选项；包外 planning/ 仅给出建议编码，不携带现场 ID。
3. 本次空库回归需先部署修复程序，在目标 schema 通过页面接入对应样例并启用自动 ID，再导入新 ZIP 和构建，以验证程序生成的表结构与模型一致。也支持先构建本包 ODS，再以“已有模型表”接入；导入 ZIP 本身不会自动建表或灌数。
4. 设备测试文件的当前直接入口为 eqp/testdata/，大屏为 eqp/screens/；历史兼容目录保留相同内容，以保持来源校验及客户工具链接，在新规划映射中归属 EQP。原始 v3/v4/202610 及历史 ZIP 不改写，禁止将历史合包作为新交付入口。
5. 线上已有 `model.pm_analytics_v3.*eqp*` 属于旧归属；新 EQP 项目是 `eqp_analytics_v1`。现有模型、维度发布状态及同名物理表需单独预览迁移，不自动删除旧节点或在相同 schema 并存构建。

ODS 包只创建空表。重复构建核验结构并保留数据；不兼容表会阻断，不自动改列或删除数据。业务字段按原始文本落地，日期、金额、布尔转换继续由 STG 完成。接入复用既有模型表时只追加，不把“全量同步”解释为清空目标表；同一文件重复接入可能产生重复业务记录，应在接入批次安排中明确处理。

ODS 结构包依赖本次平台导入支持及随包交付的 dbt 宏。旧平台不能仅靠导入新 ZIP 获得完整能力。程序发布使用正式构建产物和部署目录配置，部署需要确认；本次已获得用户授权直接发布前端镜像。

## 验证与重建

在仓库根目录执行静态一致性及失败场景回归：

```sh
python3 -B worklog/v2.2.3/s10/it/manage.py check --origins
python3 -B -m unittest discover -s worklog/v2.2.3/s10/it -p 'test_*.py'
```

[verification.json](verification.json) 是静态资产检查；[runtime-verification.json](runtime-verification.json) 记录隔离 PostgreSQL 上的实际建表、写入、重复构建、下游执行和选定业务数值对账。它们不代表运行中平台的页面验收。具体覆盖和缺口见 [REVIEW.md](REVIEW.md)。

原始 732 个文件保留在 ../v3、../v4、../202610。[manifest.json](manifest.json) 记录 261 份原资产的来源、转换和哈希；[source-inventory.json](source-inventory.json) 记录全部来源库存；[ods-manifest.json](ods-manifest.json) 记录新增 17 个结构模型及建表宏哈希。修改生成资产时修改来源/生成器，再执行 manage.py sync，禁止手改生成文件。

正式 ODS ZIP 入口仅允许固定开发目录、v2.2.3 分支和干净的已提交工作区：

```sh
python3 -B worklog/v2.2.3/s10/it/ods_package.py build --dbt /path/to/dbt
```

入口使用真实 dbt parse 生成 manifest，不需要连接目标库。包内包含宏、声明、SQL 和 manifest；ods-release.json 记录源提交及包 SHA256。平台和 dbt 镜像另走 builds/dts-build.sh 正式构建入口。

2026-10-15 ODS 平台/dbt 历史交付核验见 [runtime-release-verification.json](runtime-release-verification.json)：构建提交 9cd27c39b，linux/amd64 离线兼容包，包含平台与 dbt 两个镜像；2567 份运行文件及镜像归档校验通过，ODS 宏与结构包一致，真实镜像 JAR 含新增导入能力。构建 DAG 由平台在派发时生成，统一工厂和生成代码均随包交付，保持环境 DAG 目录为空。容器部署、运行时现场认证及页面验收尚未执行。


## 独立模型包正式构建

沿用既有模型包构建入口，从固定开发目录、v2.2.3 分支、干净且已提交的源码构建：

```sh
python3 -B worklog/v2.2.3/s10/it/pjm/models/build_integrated_package.py \
  --domain all --output-dir builds/offline/model-packages/file-ods-alignment-20261018
```

执行前须通过仓库 Maven 入口运行 `FileOdsContractTest`，从固定源码导出实际 JDBC/Addax SQL。入口复用已核验的 ARM64 dbt/PostgreSQL 镜像，在隔离数据库先执行这些 SQL 并接入样例，再执行真实 parse、完整 build/tests、重复 build、ODS 重复构建及 docs/catalog；对账设备金额逐级汇总、叶子任务计数、七个标准节点及日期状态。交付 ZIP 和 SHA256、源提交、镜像 ID、模型数量及对账结果在输出目录记录。它不部署或修改运行中的平台。
