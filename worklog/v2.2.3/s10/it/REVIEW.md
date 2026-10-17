# S10 资产审查

## 2026-10-17 当前补充

当前模型交付已拆为独立 PJM/EQP 一体化包：PJM 73 个 SQL 节点、53 个可导入模型；EQP 17 个 SQL 节点、14 个可导入模型。设备任务、节点和付款归属 EQP，包内不写数据域、集市、业务过程和主题属性。当前入口以 [总说明](README.md)、[PJM 模型](pjm/models/README.md) 和 [EQP 模型](eqp/models/README.md) 为准。

设备大屏已完成层级甘特源码与模板修复，支持客户序号、无节点父级、筛选祖先保留和节点明细。34 项相关前端测试、5 项辅助测试、21 项资产回归、528 项隔离设备业务断言通过；实际 Chromium 95 的五级层级与窄屏检查通过。正式 ARM64 前端包已从应用提交 `c01b0c4aa` 构建并核验，详见 [设备屏验证记录](pjm/screens/evidence/eqp-gantt-tree-20261017/release-verification.json)。

后续已获得用户直接发布授权，从 `287e2833b` 经正式入口构建前端镜像并通过既有部署 Compose 更新该服务，未制作升级包。新模板在真实数仓返回 20 台设备、89 行，Chromium 95 桌面及窄屏的五级层级、展开收起和节点明细通过；临时验收草稿已归档，原有屏配置保持原样。详见 [部署验收记录](pjm/screens/evidence/eqp-gantt-deployed-20261017/deployment-verification.json)。全栈辅助预检仍未通过，不将此次前端发布描述为全栈升级。下文保留 2026-10-15 初次审查的历史结论和证据；旧合包入口、设备归属及当时的测试数量不代表当前交付状态。

## 2026-10-15 历史审查

审查日期：2026-10-15。资产来源基线见 `source-inventory.json.sourceCommit`。范围覆盖 `v3`、`v4`、`202610` 下全部 732 个受 Git 管理文件，包括 ZIP 成员、模型 SQL/YAML、target 元数据、测试 Excel/CSV、大屏 JSON、生成器、HTML 原型、指标及历史验收资料。完整文件哈希及分类见 [source-inventory.json](source-inventory.json)。分类不代表对每份业务需求作了客户签字确认。

## 发现与处理

| 优先级 | 发现及证据 | 影响 | 本次处理 / 剩余工作 |
|---|---|---|---|
| P1 | `v4/pjm/dbt_model/target/manifest.json` 只有 76 模型，缺 `biz_dws_eqp_task_rollup`；13 个设备采购模型的 raw_code 与源码不同，节点源仍是旧宽表 `ods_eqp_node_plan` | 用源码目录 target 打包会把新 SQL 与旧血缘、旧字段混装 | IT 从 10 月 ZIP 取匹配的 manifest/catalog；77 份 SQL 与 raw_code 一一一致，源为 `ods_eqp_node_plan_import`。旧 target 留作历史，不能用于当前包 |
| P1 | `v4/pjm/pjm-dbt-model.zip` 是早期包；10 月包才有新的设备采购任务汇总与长表链路 | 现场可能导入错误版本 | 主线明确选 `202610/pjm-dbt-model-20261014.zip`，原样复制，SHA256 `0ce54d5f6e9288fa19a5d0a381cc9c8c3e4218f26f1199dfc9bef058b25ab8f7` |
| P1 | 12 份 `v4/pjm/screen-instances/*.json` 均为 schemaVersion 3；当前服务端最大版本是 2（`source/dts-analytics/.../ScreenSpecValidator.java`） | 平台导入会拒绝 | IT 只适配版本字段，记录转换；布局/交互缺陷并未借此关闭 |
| P1 | `v4/finance/finance-dbt-model.zip` 多份 SQL/YAML 与当前源码不同；源码 target 的 raw_code 是 `--placeholder--` | 旧包/假元数据不能证明财务模型可用 | 选与当前源码一致的 `finance-dbt-model-reverse-import.zip`；不带 placeholder target。SHA256 `745fef27442d95960c6d5df4b7084ed0d20746c2a3e29a29253bc83e2e357b9f` |
| P1 | 原财务 README 声称有 4 CSV 和 `load_test_data.sql`，实际只有 Excel；PJM README 也引用不存在的加载 SQL | 按说明无法复现接入 | 从财务 Excel 提取 4 CSV，逐值对账；统一说明使用平台文件接入，不提供虚假的加载命令 |
| P1 | 财务 DDL 有 `DROP TABLE ... CASCADE`；设备采购原加载 SQL 有 `TRUNCATE` 且未包事务 | 在已有数据的库误执行会破坏状态 | 本次不执行这些脚本；DDL 作为参考，接入步骤明确目标测试环境。设备采购旧加载脚本仅通过来源索引追溯 |
| P2 | v4 战略页白底白字、表格空间不足、静态样例、标题与 SQL 列含义不一致；多数导航未配置 actions（已有改版审查） | 能导入仍可能不可读或无法操作 | 保留明确的待页面验收状态。v5 两个配色方案归入 candidates，不自动替客户选定 |
| P2 | `gpmc-eqp-tracking-1014.test-db1.json` 硬编码测试库 1；旧说明带测试页面编号 | 换环境可能绑定错误连接或跳错页面 | 主线只选 `{{DATABASE_ID}}` 版本；真实 ID 在目标环境配置，原绑定版本留历史 |
| P2 | HTML 原型有独立的 Python 指标算法、固定 2026-10-14 基准日和展示型筛选；vendor 缺失时访问 CDN | 原型数值和交互不能替代实际模型/离线生产能力验收 | 单列 prototypes，保留本地依赖，说明限制；Chrome 154 截图不作为 Chrome 95 验收 |
| P2 | PJM 预算快照为 2026-08-12；财务与 PJM 使用不同项目编号；设备采购状态又依赖运行日 | 不能直接宣称跨域项目闭环，也不能拿历史逾期数作恒定断言 | 保留原始数据和金额单位，统一记录快照日、项目范围与刻意异常；需要跨域关联时另备共同主数据 |
| P2 | 包内/目录 README 尚有“76 模型、77 指标”等历史数字；当前模型清单 77，指标注册表 93 | 文档与资产版本易混淆 | 统一入口给出实测计数，旧文档保留历史来源；模型数与业务投影数分开解释 |
| P3 | v3 大屏/9 张旧 ODS 样例、旧打包脚本仍有历史引用；target 还有 compiled/run SQL、缓存、图文件、备份 | 全量搬运会把不同年代、不同用途的文件混为一套 | v3 及设计资料保留原位；完整库存可查。IT 只选当前匹配资产，不携带运行日志、旧包和缓存；manifest/catalog 仅在所选包要求时保留 |
| P3 | 专利验收记录描述过多个不同文件名和 SHA，现存包名为 `patent-model-import-20260907.zip` | 不能拿其他包的历史验收直接背书现包 | 原样收纳当前包和单维度源码，标注无外部来源；不声称本次重新通过平台应用 |

## 统一后的对应关系

- PJM：10 ODS → STG/事实/维度/汇总/应用 → 12 原有大屏；设备采购：3 ODS → 同一项目内 14 模型 → 1 设备采购大屏。共享模型工程共 77 模型，13 来源。
- 财务：4 ODS → 24 dbt 模型（4 STG、12 DWD、4 DWS、4 ADS）；当前目录没有财务平台 JSON，记录缺口，不伪造大屏。
- 专利：1 静态维度，无 ODS，无大屏。属于逆向建模样例，不能当成完整专利业务应用。
- CSV/Excel 逐值对照共 17 张 ODS、364 行；设备采购原始工作簿的 3 个导入 sheet 同时对照独立 Excel。
- 13 主线大屏及 2 候选都使用数据库占位符，SQL 引用表必须在所选 77 模型中。此检查不覆盖 SQL 执行与列级语义。

## 本次业务目录与 ODS 功能

一级目录已按 pjm、finance、patent 组织，内部分为 models、testdata、screens、planning；预算和设备付款保留 FINANCE 域，6 个数据域没有按目录重复创建。数仓规划五类清单、16 个过程、2 个集市、13 个主题域有完整引用检查，均标为 TEST_BASELINE_NOT_APPLIED，尚未在平台落库。

新增全部 17 个 SOURCE/ODS 结构模型，使用显式 dts_ods_landing 标记、SCHEMA_ONLY 构建模式、随包宏和自增 id。包无外部 source，先构建空表后接入，再导入下游包。普通模型包不自动进入此模式。兼容表重复构建只核验并复用；不兼容表阻断，数据保留。业务列为 text，沿用既有 STG 转换，不执行旧 DROP/TRUNCATE 脚本。

源码变更限定于 dbt 包转换、规范模型映射、新 ODS 契约辅助类与 schema-only 宏；数据接入继续使用既有 SOURCE/ODS 目标解析、结构校验及只追加写入路径，没有另造接入实现。设计与验证步骤见 [ODS-DESIGN.md](ODS-DESIGN.md)。

## 验证边界

- **源码/静态资产**：[verification.json](verification.json) 记录当前 261 份选定资产、17 组 CSV/Excel 的 364 行逐值对账、15 份 JSON 的引用检查、五类规划引用及 17 张结构契约检查；原 732 个文件全部保留。11 个资产回归覆盖文件漂移、CSV/Excel 分歧、错误数据库绑定、过期 manifest、规划缺失/重复数据域、ODS 自增和宏漂移。
- **后端回归**：[source-verification.json](source-verification.json) 记录 58 个相关测试通过，覆盖结构包导入/校验、普通包兼容、SCHEMA_ONLY、接入目标解析、已有表结构守卫以及不生成破坏性 SQL 的绑定接入路径。扩大执行 AddaxJobServiceTest 时，既有数据库分表省略字段用例出现 reader=8/writer=2 错误；本次未改动该实现，独立记录，不宣称全模块全绿。
- **真实 PostgreSQL/dbt**：[runtime-verification.json](runtime-verification.json) 记录原生 PostgreSQL 16.15、dbt 1.10.22 的隔离 schema 实测：17 表创建、364 行写入、自增及默认值、重建行指纹不变、PJM 77/财务 24 下游模型执行、不兼容结构阻断且保留数据。PJM 3 个 warn 来自刻意异常样例，财务无 warn。临时 PostgreSQL 发行包缺少 LLVM，测试关闭可选 JIT，不修改模型 SQL。
- **业务数值**：独立从 CSV 计算并对照 632 项结果（PJM 539、财务 93），覆盖预算三本账及超支、计划月节点数、设备各任务五类金额逐级汇总和全部合计、140 个标准节点的日期/运行日状态、年度基金收支余额及使用率、全部/重大/非重大项目经费、合同/个人辅助余额和借贷合计。不是全部 93 个 PJM 指标、所有脏数据组合或客户签字口径的穷尽证明。
- **正式构建/交付包**：ODS ZIP 从干净已提交源码经 ods_package.py build 生成，真实 dbt parse 产生 manifest；状态与源 SHA/包 SHA 以 ods-release.json 为准。平台与 dbt 镜像已从干净提交 9cd27c39b 经 builds/dts-build.sh 正式构建，产出 linux/amd64 离线兼容运行包。详见 [runtime-release-verification.json](runtime-release-verification.json)：2567 份运行文件、两个镜像归档、宏、声明的模型路径、实际 JAR 及镜像内 dbt 依赖核验通过。构建 DAG 按平台执行绑定动态生成，生成代码与统一工厂在包内；空 DAG 目录为正式入口的预期行为。镜像记录的运行时认证状态仍为 NOT_CERTIFIED，未冒充现场认证；部署和真实页面待验收。
- **容器部署/真实页面**：本次未部署到 /data/dts-stack，未通过运行中的平台完成 ODS/下游包导入和文件接入，也未逐屏验收 Chrome 95。前一阶段 15 份 JSON 的本地 ScreenSpecValidator 检查不等于当前现场验收；后续来源中的设备大屏更新已同步，页面仍待验收。节点计划离线工具字节未变，其既有 Chromium 95 证据继续仅适用于该工具。

正式部署、规划落库、平台接入和页面验收必须使用同一提交的正式包及镜像；部署确认是下一阶段边界，不能通过复制文件或容器内补丁跳过。
