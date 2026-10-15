# S10 资产审查

审查日期：2026-10-15。基线：`288656e78e9c17d232fd044e1332c1b9678246a5`。范围覆盖 `v3`、`v4`、`202610` 下全部 732 个受 Git 管理文件，包括 ZIP 成员、模型 SQL/YAML、target 元数据、测试 Excel/CSV、大屏 JSON、生成器、HTML 原型、指标及历史验收资料。完整文件哈希及分类见 [source-inventory.json](source-inventory.json)。分类不代表对每份业务需求作了客户签字确认。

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

## 验证边界

本次源码/资产检查结果见 [verification.json](verification.json)：261 份生成资产核验通过；17 张 ODS 共 364 行通过逐值对账，另用 SheetJS 独立读取复核通过；7 个回归覆盖文件漂移、CSV/Excel 不一致、模型 manifest 漂移及数据库 ID 固化等失败场景。15 份 JSON 的 186 条 SQL 查询引用表均存在于所选模型；用当前服务端实际 `ScreenSpecValidator.validateForWrite` 做本地格式检查，15 份均零错误、零警告。原始模型 ZIP 和离线转换 HTML 保持原校验和，没有重新生成正式交付包。

本次未执行正式构建/交付包构建、容器部署、真实数据库 dbt build、平台模型/大屏导入或逐屏 Chrome 95 验收。历史 `dbt build`、页面编号和截图仅是原版本记录；不能视为本次目录整理后的环境验收结果。
