# F2 二次审查与修复（2026-10-24）

基线：远程 `116.204.84.99`，开发目录 `/opt/prod/s10/v2.2.3`，分支 `v2.2.3`，提交 `be04af68c227a1f3f88b5a4ff58e3f3a6df66723`，开始时工作区干净。本轮用户授权先 review 再修复；未操作 `/data/dts-stack`、现场业务库、应用镜像或运行服务，未执行部署。

## 复核结论与实现

T10 已补上自动迁移、422 和运行级更新的事务提交；保留 84.99 首批部署验证的既有事实。分库继续推迟，不增加数据库或修改已发布 changeset。此前五个边界问题仍存在，本轮处理如下：

1. **后台写回覆盖用户编辑**：升级补算和定时重算改用独立的短事务条件 UPDATE，只更新密级、快照、证据和时间字段，以读取时的 `updated_at` 校验行未变化，且不允许恢复已归档对象；发生冲突抛出可记录的异常，不 merge 旧实体内容。普通编辑/导入仍沿用原有保存路径，不在 HTTP 调用外包长事务。
2. **固定前 25 项导致后续饥饿**：重算按 ID 游标轮转，到末尾后从头开始；未定级、失败项也前移游标，单项异常只记日志，不中断后续对象。游标为服务进程内状态，重启从头开始，不增加数据库结构。
3. **平台迁移超时仍报成功**：只接受平台迁移完成状态；未运行且存在旧密级、运行中、暂停、未知、失败均不能完成升级。只有确实没有旧密级需要迁移时，允许无迁移运行记录。
4. **旧 FAILED 使等待失效**：analytics 的 FAILED 会被 worker 重试，检查不再立即退出，继续使用配置的等待预算。
5. **快照 ID 存在被误标 CURRENT**：两个数据库只读清单增加平台消费者状态及依赖有效性、本地快照 ID/版本/阻断状态，逐个比对；有效兜底快照保留 `LEVEL_06PATCH`，其他为 `MISSING`、`STALE`、`BLOCKED`。平台依赖校验沿用 `requireCurrentConsumer` 的 ID/版本/密级/传播状态规则。

共享检查仍由单脚本 apply、分步 09、diagnose 调用，两套升级入口使用同一实现。通用平台调用失败不再被直接诊断为“上游未定级”。没有放宽人员权限、公开链接、预览或导出规则；T11 管理入口仍按其任务单处理。

## 影响分析

GitNexus MCP 未提供；远程 CLI 先前已因 `libssl.so.3` 缺失不可用，本轮未安装依赖或修改索引。按 F2/C12/C27 记录替代证据：

- `deriveLegacyScreen` 的生产调用者是迁移 SCREEN 分支；`recomputeLegacyFloorScreen` 的调用者是定时重算批次。普通 `deriveScreen`、编辑保存保留原行为。
- `saveScreenSnapshot` 只在本服务内使用，新增后台分支调用 repository 条件更新；不改表结构或跨服务 API。
- `recomputeLegacyFloorScreens` 由 upgrade worker 触发；游标变化仅影响重算顺序。
- `dts_classification_read/check` 由 apply、steps/09 和 diagnose 使用；SQL 都是只读事务。
- 涉及密级写回，按较高影响路径处理；用实际 JPA 持久化测试验证内容保留、用调用者测试回归访问相关路径。

## 验证

- **RED**：新 JPA 并发编辑用例在旧实现不抛冲突并覆盖内容；26 个大屏的批次用例第二次仍返回 0；脚本在 `APPLY_RUNNING` 时返回成功。回归分别定位到实际行为，不以编译失败作为 RED。
- **Java**：断网 ARM64 Maven 容器（`maven:3.9.9-eclipse-temurin-21`），仓库 Maven reactor `-pl dts-analytics -am`，选择引用改动类的 18 个测试类。143 项：142 通过，1 项 `AnalyticsClassificationMigrationPostgresTest` 因未提供 `DTS_PG_TEST_CONFIG` 跳过。JPA 并发用例使用 H2，验证并发修改后旧写回被拒绝、内容保留，以及正常后台写回只更新密级。
- **离线脚本**：正式测试入口 `bash worklog/v2.2.3/upgrade/v3/tests/run-tests.sh`，207 项通过，Docker/Compose 为替身；新增 8 项共享检查边界、3 项 apply 用例。分步入口保留失败后重跑验证。
- **真实 PG SQL**：`DTS_RUN_PG_TEST=1 bash worklog/v2.2.3/upgrade/v3/tests/integration-classification-check.sh`，4 项通过：原密级兜底有效、上游变化被拒、依赖版本一致可用、本地旧版本被拒。使用独立 `postgres:17.6` 测试容器，`--network none`、无端口、无部署挂载、PGDATA 为 tmpfs；结束后清理。仅验证检查 SQL，不等同于全量业务库迁移演练。
- 脚本仍只依赖 Bash、awk、coreutils、Docker 和容器内 psql，客户离线运行不需要 Python。
- `git diff --check`、变更 shell 文件的 `bash -n` 通过。详细本轮测试日志在构建机 `/tmp/dts-f2-review-{red,green,regression}-20261024.log`、`/tmp/dts-f2-v3-{all,final}-20261024.log`、`/tmp/dts-f2-pg-check-20261024.log`。

正式构建/交付包、应用容器部署、真实页面验收：本轮均 **NOT_RUN**，不沿用上一包的验证结果宣称本轮已部署。修改尚未 commit/push。
