# 迭代起点 · 2026-12-15

[返回 Sprint](../README.md) · [验收册](README.md) · [领域画像](../assets/domain-profile.md) · [非功能预算](../assets/nfr-budget.md)

**基线提交**　`dts_cepri/main@d4023f083`（2026-12-15 14:38 UTC），工作区干净。相对原方案基线 `d39ef7599` 新增 5 个提交：`991c06f37` 品牌定制、`090bf253b` 环境隔离 + RES 预览 + Sprint 规划、`520a70f11` 移除非涉密警示横幅、`440d3854c` RES-01 标准包与指标模板、`d4023f083` RES 回查/精度/预览状态加固。

| 对象 | 可复核事实 | 仍需验证 |
|---|---|---|
| 仓库 | 以上 5 个提交均已进入 `main`，本 Sprint 的代码草稿全部可按提交号复核，没有未提交改动 | 正式受测版本在 M1 前重新冻结并记录 SHA |
| 环境 | 本地开发栈 Compose 项目名为 `dts-cepri-dev`，入口 `dts.dev.yuzhicloud.com` / `dtsadmin.dev.yuzhicloud.com` 返回 200。该栈自带独立 PG（数据目录 `dts_cepri/.local/runtime/services/dts-pg/data`）。**`dts-proxy`、`dts-keycloak`、`dts-kafka`、`dts-openmetadata`、`dts-airflow-*` 等基础设施沿用固定容器名，与 v2.2.5 开发栈互斥**。2026-12-15 用户确认已在本机删除 v2.2.5 开发栈容器，本机现只运行 cepri 栈；v2.2.5 的 PG 数据目录与 2 个 `dts-v225-dev_*` 数据卷保留 | 使用方式见[环境互斥](#环境互斥)。F2/S1/T01 仍需复核业务账号、密级、受管空目标 |
| 入口 | [业务端](https://dts.dev.yuzhicloud.com)、[管理端](https://dtsadmin.dev.yuzhicloud.com)，[菜单种子](../../../../source/dts-admin/src/main/resources/config/data/portal-menu-seed.json) | 菜单配置不证明业务角色已有访问权 |
| 接入 | 上传解析与原值回查已识别 RES，详见 [Sprint 账本](../README.md#现状勘察账本context-ledger) L03～L08 | 任务保存、执行预检、写入、修订均未实现。RES 写入被前端准入显式拦截（账本 L10） |
| 标准 | 平台内置标准包 `wind-res-01-standards` 已进入 `manifest.json`，另有平台侧 `wind/res-01-dictionary.tsv`（账本 L13～L15） | 与接入侧字典的同步测试会在找不到文件时跳过，见 [F1/S1/T04](../features/F1-风电变量标准与算例管理/stories/S1-核对并发布%20RES-01%20变量模板/T04-收敛字典单一来源与防漂移测试.md) |
| 非目标改动 | `440d3854c` 中的指标模板 `TPL_WIND_DESIGN_SIMULATION` 及其 Liquibase 变更已进入 `master.xml:365` | 已列为本 Sprint 非目标，回退见 [F1/S1/T05](../features/F1-风电变量标准与算例管理/stories/S1-核对并发布%20RES-01%20变量模板/T05-回退非目标指标模板.md) |
| 正式交付 | 仅编制计划 | 未执行正式构建、打包、部署或业务用户验收 |

## 本机测试证据

以下为本机 `target/surefire-reports` 中的结果。报告生成时间晚于 `ResFileParser.java` 最后修改时间（14:31:51），早于提交时间，可作为 `d4023f083` 对应代码的开发期证据。本会话未复跑，正式测试时按 SHA 重跑并归档脱敏结果。

| 测试类 | 报告时间（UTC） | 结果 | 证明范围 |
|---|---|---|---|
| `ResFileParserTest` | 14:32:30 | 4 项通过 | 25 份样例离线解析与工作簿逐列比对，容差 `max(1e-9, \|预期值\| × 1e-10)`，计数与零值精确比对；`readSourceRow` 行号边界 |
| `FileSourceRowServiceTest` | 14:32:19 | 12 项通过 | 加密文件原值回查 |
| `StandardPackageBuiltinServiceTest` | 14:33:16 | 6 项通过 | 标准包校验；两份 TSV 的 code/unit/field 比对（**仅当接入侧文件存在时执行**） |

这些测试只证明离线解析、加密回查和标准包契约，没有任何样例被导入业务目标。C01～C12 全部未执行。

## 待处理的已知问题

| 问题 | 位置 | 处理任务 |
|---|---|---|
| 均值求和：循环按 Kahan 累加、最终按 Neumaier 方式加补偿，二者不一致；样例上影响可忽略，但正负大数抵消时 Kahan 失效（`[1e16, 1, -1e16]` 均值得 0） | `ResFileParser.java:65～86` | [F2/S2/T05](../features/F2-手动上传与解析核对/stories/S2-识别格式并核对全文件质量/T05-修正均值补偿并按预算校准上限.md) |
| 单元格上限 `MAX_CELLS = 2,000,000`，189 列时单文件最多约 10,582 行（10 Hz 约 17.6 分钟） | `FileParsingLimits.java:27` | F2/S2/T05，预算见 [nfr-budget](../assets/nfr-budget.md) |
| 文件末尾空行被判为“缺少数据行”错误 | `ResFileParser.java:217` | F2/S2/T05 |
| 字典同步测试在找不到接入侧文件时静默通过，且不比对标准包 CSV 与 `status` 列 | `StandardPackageBuiltinServiceTest.java:184` | F1/S1/T04 |
| 接入侧 `status` 由“说明是否等于『待释义』”推断，平台侧为显式列 | `ResFileParser.java:52` | F1/S1/T04 |
| `dts-analytics` 默认查询上限 2,000 行，6,001 点单算例会被截断 | `MbqlToSqlService.java:96` | ADR-04、F5/S1/T01 |

## 环境互斥

cepri 开发栈与 v2.2.5 开发栈共用固定容器名和宿主机 80/443 端口，不能同时运行。

**已定（2026-12-15）**　用户已在本机删除 v2.2.5 开发栈容器，本机按**分时使用**处理，当前只运行 `dts-cepri-dev`。约束：

1. v2.2.5 的数据目录 `/opt/prod/s10/v2.2.5/.local/runtime/services/dts-pg/data` 与 `dts-v225-dev_*` 数据卷保留，cepri 栈不得读写或删除；
2. 如需在本机重新启用 v2.2.5 开发栈，先停止 cepri 栈，再从 v2.2.5 开发目录启动，切换前后记录项目名与数据目录；
3. 若今后需要两套栈并存，另建任务参数化基础设施容器名与端口，不在本 Sprint 范围内。

该事项不再阻塞 G0。
