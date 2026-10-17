# 运维流程优化与 Chrome 验证（2026-10-17）

状态：源码与定向测试通过；隔离页面 Chrome 点击验证通过；正式构建、部署与真实账号验收分别记录，不合并宣称完成。

## 分析与实施范围

用户要求先分析，再优化任务运维过程，最后手动调用 Chrome。目标路径为：发现异常 → 定位本次运行 → 查看实际执行步骤和日志 → 进入既有任务/调度入口 → 返回确认结果。沿用现有菜单、运行概览和台账，现场数据质量 ADVISORY 策略保持原配置。

| 能力 | 查明的问题 | 已实现行为 |
|---|---|---|
| 实例查询 | 状态/类型变化不触发查询；旧请求可能覆盖新结果 | URL 保存查询条件，筛选立即查询，只接受最新请求；失败提供重新读取入口 |
| 运行记录 | 接入记录与 Airflow 镜像重复，准备占位混入列表 | instances 复用 overview 的 realRuns 规则；成功/失败状态别名使用同一口径 |
| 页面操作 | 内部类型枚举直接展示；操作按钮挤出屏幕 | 中文名称/状态，详情、查看日志、更多三个入口，操作列固定在右侧 |
| 关联导航 | 接入源任务使用台账 UUID；资产列表参数不被目标页面消费 | 返回真实接入 task/execution ID、source/asset/plan ID，跳转至已有有效路由；缺少关联时说明不可用 |
| 日志 | 写死 dbt_run 和第一次执行；步骤读取失败被当作空数据 | 查询真实 task_id/try_number，优先失败/运行步骤；日志中心共享实例查询，按行 ID 隔离同名 run；支持刷新步骤和历史次数 |
| 调度 | 提交运行后只有提示，难以返回本次运行 | 使用提交响应中的 DAG/runId 查看本次实例；最近运行使用所属绑定 DAG；保留服务端 allowedActions；每批最多并发读取 3 个规划 |
| 补数 | 通用日期 payload 不具备托管模型所需的签发上下文 | 前后端拒绝以通用补数触发 dts_release_build_/dts_plan_；引导至调度计划；普通补数校验日期，提交前加锁防双击 |

列表仍限定最近 200 条台账记录内查询，页面已明确告知；本次没有实现完整历史分页或通用任务终止/重试命令。后两项仍引导到源任务或调度计划，不以本地改状态代替执行控制。

## 开发与影响分析

- 远程服务器：116.204.84.99；开发目录：/opt/prod/s10/v2.2.3；分支：v2.2.3。
- 初始提交：d8b7bc87f7df6e9ad71c25c84939f2753a31dc75。期间另一会话提交 02520779890cafa49ea38ad884968fb03ecdc14c；保留该提交及用户财务/专利模型和方案文件。
- 修改前执行 GitNexus impact。listInstances/createBackfill 的直接入口为 OpsResource；页面沿用静态路由和动态菜单解析入口，没有修改全局 API 客户端、模型发布状态机或 DAG 生成器。
- 初次 staged detect-changes：14 个源文件、9 条运维查询/展示流程，累计评级 HIGH，已向用户报告。
- 图谱增量刷新曾产生无效节点关联并报 CRITICAL；没有把无效结果当成真实依赖。完整 --force 重建成功后，loadLog 的直接调用为日志页及展开区（LOW），PlanExecutionSchedulePanel 的直接调用为 OpsInstancesPage（LOW）。最终 staged detect-changes 为 16 个文件、155 个符号、14 条运维查询/展示流程，累计 HIGH；提交前再次执行检查。
- 主机 Git 2.23 低于 lefthook 1.11.11 所需 2.31；工具容器 Git 2.43 可运行 hook runner，但没有完整的逐命令输出，因此不将 runner 返回码作为完整检查通过证据。Biome 和 tsc 独立执行并记录。

## 源码验证

| 检查 | 结果 |
|---|---|
| 新实例组件与辅助函数 | 8 + 5 项通过，覆盖即时筛选、URL 定位、请求竞态、错误反馈、实际执行次数和紧凑操作 |
| 日志组件 | 7 项通过，覆盖 DAG/run 精确定位、指定步骤、缺失步骤、读取错误、Airflow 重试后刷新次数 |
| 共享日志抽屉 | 5 项通过，覆盖采集 API、历史 dbt、实际 Airflow 步骤、参数缺失与旧响应覆盖 |
| 调度组件 | 7 项通过，含提交响应中的 DAG/runId 跳转 |
| 补数组件 | 3 项通过，含托管模型禁用、异步校验前防双击和读取错误 |
| 既有实例操作规则 | 4 项通过 |
| 页面和路由 source-contract | 6 项通过 |
| OpsService 定向 JUnit | 10 项通过（新增 3、既有真实运行口径 5、规划指标 2） |
| Biome | 14 个涉及的前端文件通过 |
| TypeScript | tsc --noEmit 通过；正式前端构建另行检查 |

前端共 39 项 Vitest 和 6 项 Node source-contract，后端 10 项 JUnit。新增实例与后端核心用例均先观察到旧实现失败，再确认修复通过。日志刷新次数新增回归已通过。jsdom 的 getComputedStyle 伪元素限制不作为浏览器验证结果。

主要命令：
```sh
# 远程 webapp，使用仓库工具目录 Node 22
node node_modules/vitest/vitest.mjs run src/pages/ops/OpsInstancesPage.test.tsx src/pages/ops/OpsLogCenterPage.test.tsx src/pages/ops/OpsBackfillPage.test.tsx src/pages/ops/PlanExecutionSchedulePanel.test.tsx src/pages/ops/opsRunPresentation.test.ts src/pages/ops/opsInstanceActions.test.ts src/components/log-preview/LogPreviewDrawer.test.tsx --maxWorkers=1
node --experimental-strip-types --test src/pages/ops/Sprint45OpsEvidence.source-contract.test.ts src/routes/sections/dashboard/opsRoutes.source-contract.test.ts
node node_modules/typescript/bin/tsc --noEmit
# 后端：正式 Maven 工具镜像，隔离网络，无生产数据库写入
mvn -o -B -ntp -pl dts-platform -am -Dtest=OpsServiceInstanceMonitoringTest,OpsServiceRealRunMetricsTest,OpsServiceWarehousePlanTest -Dsurefire.failIfNoSpecifiedTests=false -Dcheckstyle.skip -Djacoco.skip=true test
```

远程执行日志：/tmp/dts-ops-ui-final.log、/tmp/dts-ops-ui-browser-fixes.log、/tmp/dts-ops-backend-green.log、/tmp/dts-ops-types-final.log。仅声明执行过的定向测试，不声明全量测试或全量覆盖率通过。

## 手动 Chrome 检查

使用独立浏览器用户目录，通过 CDP 直接操作真实浏览器，包含鼠标点击、DOM 定位、截图和实际组件请求参数核对。入口为隔离页面，明确显示“API 使用测试夹具，不连接客户数据”。页面使用本次源组件及实际 AntD 表格/弹窗；外围导航、上下文区域和 API 使用夹具。未将夹具验证记作真实部署验收。

- Google Chrome 154.0.8037.97：失败筛选、详情完整运行编号、更多操作、执行步骤展开、dbt_build 第 3 次日志定位。
- Chromium 95.0.4638.0（实际二进制版本）：失败筛选、模型补数禁用、日志定位；1366×768、900×768 布局检查。900 宽度下 documentWidth=900，状态及三个常用按钮可见。
- 隔离通道不支持 Vite HMR WebSocket，存在该工具通道的网络错误；页面点击阶段未捕获新的 Runtime exception。不能据此宣称正式环境控制台/网络全部无错误。
- 正式站点 https://bi.test.yuzhicloud.com 已使用用户提供的测试账号登录，并只读检查 /ops/instances。现网仍为旧版，存在采集/Airflow 重复台账及内部枚举展示；本轮源码尚未部署。凭据不写入仓库、报告或截图。
- 这里的 Chromium 95 结果为源组件隔离验证，正式 legacy 交付包的登录后验收待用户确认部署后执行。

截图及浏览器参数记录放在本目录 evidence/。调度精确跳转、日志中心和模型补数引导的补充记录以 browser-evidence.json 为准。

## 正式交付与待办

release-images.conf 由同一仓库 imgversion.conf 复制，仅变更本次 dts-platform 与 dts-platform-webapp 两个镜像标签，防止覆盖其他会话构建的通用标签。正式入口：
```sh
DTS_BUILD_EXPECTED_SHA=<已提交 SHA> DTS_BUILD_TIMESTAMP=<时间戳> IMGVERSION_FILE=<干净源码目录>/worklog/v2.2.3/s10/it/ops-20261017/release-images.conf bash builds/dts-build.sh --image dts-platform dts-platform-webapp --legacy --opmanager-output <交付输出目录>
```

构建使用远程 /opt/prod/s10/v2.2.3/builds/dist/ 下的干净、同分支源码 checkout，保留根工作区用户改动。提交 SHA、镜像 ID/架构、版本清单、交付包校验和由正式构建产出与单独交付记录保存。部署目录 /data/dts-stack 未修改。

部署/升级前必须依照根 AGENTS.md 获得用户确认。真实 Chrome 已登录，变更版本的真实页面验收待用户确认正式升级后执行。

前期审查发现的 dbt 导入测试保留、最终回调与 Airflow 终态一致性、运行同步幂等、增量去重确定性等运行时风险，不在本轮页面和运维入口修改中宣称解决，应按原审查清单继续闭环。

## 正式构建预检修正

首次以 release-images.conf 启动正式构建时，27 项契约中有 2 项失败，未生成镜像。原因是外层 IMGVERSION_FILE 泄漏到临时仓库，覆盖其测试配置。tests/run-contract-tests.sh 在已有提交 SHA/时间戳隔离处增加 IMGVERSION_FILE 的子进程隔离；正式构建保留原版本清单。GitNexus 对 Bash 文件评级 UNKNOWN，人工确认入口为 builds/dts-build.sh，范围为 27 个契约测试子进程。

修正后带外层自定义版本、提交 SHA 和时间戳运行完整契约，27 项全部通过；日志 /tmp/dts-ops-contract-env-green.log。正式升级包仍通过同一正式入口重新构建，不使用跳过契约标志。预检修正提交 0a86b8c7a 在运维实现 840e63635 基础上仅追加该启动脚本和本报告。其首版交付包已完成验证，但因下述日志消费者补充修正而被 r2 替代，不部署首版。

## 日志消费者补充修正（r2）

复核真实 LogPreviewDrawer 时发现页面传参之外的两个缺口：历史 DBT_RUN 缺少 DAG 时没有保留既有日志入口；共享抽屉尚未实现 INGESTION_TASK。保留历史 dbt API，采集日志改为既有 getExecutionLog(taskId, executionId, {scope: all})；带回真实 DAG/runId，进入日志中心后精确定位本次运行。切换或关闭抽屉时忽略过期异步响应，避免旧日志覆盖新任务。

新增回归在修正前观察到 6 项失败，修正后 39 项 Vitest、6 项页面契约及类型检查通过。执行日志 /tmp/dts-ops-preview-red.log、/tmp/dts-ops-r2-tests.log、/tmp/dts-ops-r2-types.log、/tmp/dts-ops-r2-source-contract.log。修改前重新完成 impact：openInstanceLog / fetchLog 为 LOW；页面及共享抽屉为 UNKNOWN，人工核对共享抽屉由 App.tsx 单点挂载，页面保持既有路由。

最终镜像使用独立标签 2.2.3-ops-20261017-r2。Chrome 的 r2 验证直接挂载实际 LogPreviewDrawer，API 仍使用夹具；覆盖真实渲染的 Airflow 步骤第 3 次、采集任务 13/执行 13 和无 DAG 的历史 dbt 日志，以及抽屉到日志中心的精确运行定位。r1 的参数展示夹具不作为实际抽屉验证依据。正式构建结果以同目录外的 delivery-verification.json 和 release-manifest.json 为准，未获确认前不执行 apply/init。
