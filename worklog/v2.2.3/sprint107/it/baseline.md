# Sprint107交付与验收基线

日期：2026-10-21；G0状态：**GAP**。此次只执行源码/文档审查，没有改变运行环境。

| 检查项 | 已获得事实/证据 | 当前结论与后续 |
|---|---|---|
| 远程开发位置 | `root@116.204.84.99:/opt/prod/s10/v2.2.3` | 已核对；本机同名目录不能替代 |
| 分支与源码 | `v2.2.3`；`4fb0cbfda30133c42342d7eb9400c683d474b8ef` | 已核对；开始时工作区干净；规划文档写入不代表实现完成 |
| 页面与API存在 | 逆向四步、检查job、预览job、配置冻结、应用/重试、批次构建的源码 | 静态存在；未访问真实页面或执行请求 |
| GitNexus | MCP不可用，索引元数据存在，登记的远程Node/CLI文件缺失 | GAP；T01恢复并刷新工具，后续符号修改前impact、提交前detect_changes |
| 后端工具/测试发现 | pom配置和测试文件已阅读；正式主构建跳过测试 | 未运行JDK/Maven或测试；T01核验正式测试入口与用例发现数量 |
| 前端工具 | package.json含build/e2e，现有Chrome95与建模Playwright配置存在；远程PATH没有Node，但可用Docker `node:22-alpine`容器执行tsc/vitest/biome（方法见下节） | 单元/组件测试已可执行，data-modeling既有失败已记录；e2e/Playwright与正式build尚未运行，由T01确认 |
| 实例与登录 | 未核验 | PENDING；T01只读核对，账号/权限/数据缺口写明 |
| 来源与测试数据 | 未读取业务数据、未构造客户运行数据 | PENDING；T11按授权准备可重复隔离数据及画像 |
| 数据库迁移 | 未执行，未新增schema | PENDING；需要改动时由对应任务设计兼容及回退 |
| Airflow/dbt/目标数据库 | 只读相关源码；未探测运行健康/认证 | PENDING；真实构建验证前核对版本、连接、凭据租约、执行目标与可用运行包 |
| 正式构建入口 | `builds/dts-build.sh --image <name...>`、`--pack`及正式清单路径 | 已阅读脚本usage；未调用构建/导出/打包 |
| 正式镜像与包 | 未产出、未核验本次制品 | NOT_RUN；T13从干净提交构建、按正式imgversion逐项核对 |
| 部署 | `/data/dts-stack`未修改、未发布、未重跑init | NOT_RUN；T13准备具体方案后部署前用户确认 |
| 真实页面/QA/业务验收 | 无本次运行证据 | NOT_RUN；T14，需实际参与者和版本证据 |

## 前端单元/组件测试基线

执行方式（不安装依赖，不改开发目录）：
1. 在构建机用 `git archive <SHA> source/dts-platform-webapp` 解到 `/tmp/<目录>`。
2. 新建一个可写的 `node_modules`，其中各项软链到开发目录 `source/dts-platform-webapp/node_modules/*`（含 `.bin`、`.pnpm`、`.modules.yaml`）。vitest 要写 `node_modules/.vite-temp`，不能直接挂只读的真实目录。
3. 运行 `docker run --rm -v <目录>:<目录> -v <开发目录node_modules>:<同路径>:ro -w <webapp目录> node:22-alpine`，调用本地二进制：`node node_modules/typescript/bin/tsc`、`node node_modules/vitest/vitest.mjs run <路径>`、`node node_modules/@biomejs/biome/bin/biome check`。不用 `npx`，以免联网拉包。
4. 本机 shell 为 zsh 时，挂载参数写成 `${NM}:${NM}:ro`，否则 `$NM:ro` 会被展开成错误路径。

2026-10-21 在 `4fb0cbfda` 上运行 `vitest run src/pages/data-modeling`：123 个测试文件中 9 个失败，779 个用例中 11 个失败、763 个通过、5 个跳过。2026-10-20 在较早的基线树上，用例数和失败数相同。此后到 `4fb0cbfda`，webapp 只有 analytics 目录的 3 个提交。

以下失败为既有失败，均不在逆向建模（`ReverseModeling*`/`ReverseImport*`）文件内，后续不得计为本期回归：

| 测试文件 | 失败用例 |
|---|---|
| `prototype/AdvancedDbtWorkspace.test.tsx` | keeps system dependencies immutable and uses the shared lifecycle callbacks；shows projection diagnostics and blocks commit while the shared model snapshot is invalid |
| `prototype/DataModelingSurface.layout.source-contract.test.ts` | lets every route-level workspace grow with its content |
| `prototype/modifierIndicator.source-contract.test.ts` | uses the governance indicator owner without atomic calculation controls |
| `prototypeReplacement.source-contract.test.ts` | connects production pages to canonical owners and keeps unsupported actions disabled；integrates the approved editor contract into the workbench orchestrator |
| `prototype/services/modelWorkbenchBusinessProcess.test.ts` | starts empty and blocks a FACT draft until a stable process is resolved |
| `prototype/services/planningContextPolicyService.test.ts` | auto-selects and hides the only active confirmed process |
| `prototype/Sprint91DualMode.source-contract.test.ts` | keeps one canonical view query and removes the duplicate advanced toolbar entry；presents one ordered model workflow and moves inspection actions out of the primary lane；replaces the consumed authoring draft with authoritative context after commit |
| `prototype/services/indicatorDefinitionBindingService.test.ts` | 整个文件加载失败 |
| `prototype/useDataModelingMenuGrant.test.ts` | 整个文件加载失败 |

路径均相对 `src/pages/data-modeling/`。biome 的既有 error/warning 由 T01 按正式检查范围记录。

密级修复 `2da3e4adb`（见 README C04）提交前，在构建机开发目录内容上按同样方式验证：tsc 0 错误；data-modeling 785 个用例中 11 个失败、769 个通过、5 个跳过，失败集合与基线完全相同；文件名含 Reverse 的 33 个测试文件、139 个用例全部通过；改动文件的 biome 为 14 个 error、1 个 warning，与这些文件在 HEAD 版本的数量相同。

## T01最小可执行路径

T01需要补齐的最小可执行路径：远程源码与工具 → 可发现并执行的单元/组件测试 → 可重复PostgreSQL集成数据 → 正式实例登录/页面 → 来源确认 → 一个小包检查与预览 → 授权数据应用 → 现有构建/结果核验。每一步记录输入、结果与失败时的责任任务。

未通过运行基线前，不将集成、QA或发布任务标READY；不依赖该缺口的设计/测试设计可继续。正式环境操作授权与源码测试的授权分开记录。

## F2 基线（2026-10-22）

G0 状态：**GAP**。本节为规划时的只读勘察，没有改变运行环境。

| 检查项 | 已获得事实/证据 | 当前结论与后续 |
|---|---|---|
| 源码 | `v2.2.3`，`9edb9c2f89c413fe4af722fb69877b5106eb2267`；开发目录工作区干净 | 已核对 |
| Liquibase | 构建机 `~/.m2` 中 `liquibase-core-4.29.2`；反汇编 `StandardLockService` 确认锁为表行、等锁每次轮询后 ROLLBACK | 两个 jar 实际打包版本由 F2/T01 核对 |
| 共享执行历史（84.99 部署库） | 只读 SQL：`databasechangelog` 517 行；按两 jar 中 changelog 路径归属 ingestion 58 行（orderexecuted 1–358）、platform 459 行（39–519）、不明 0 行 | 方法可用于 D07；现场库须由 F2/T01 另行统计 |
| 跟踪表配置 | ingestion 仅配置 change-log；platform `LiquibaseConfiguration` 从属性读取跟踪表名 | 改表名只需配置，见 C18 |
| Compose 依赖 | platform 依赖 ingestion `service_healthy`（`docker-compose.legacy.yml:444-445`）；platform/ingestion 未设置固定 `hostname:` | 去依赖由 F2/T05 随正式包发布；不在 `/data/dts-stack` 手改 |
| 隔离演练环境 | 未准备 | PENDING；F2/T10/T11，不在正式容器上注入故障 |
| 现场库副本 | 未取得 | PENDING；F2/T01，只读 |
| 会话锁扩展 | 未引入，未验证 | PENDING；F2/T01 收集信息、F2/T04 评估 |
| GitNexus | 同 F1：不可用 | GAP；编码前恢复或记录替代证据 |
| 正式构建/部署/运行验收 | 未执行 | NOT_RUN；F2/T12，部署前用户确认 |

