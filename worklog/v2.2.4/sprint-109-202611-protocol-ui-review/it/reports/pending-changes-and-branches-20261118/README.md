# 待提交改动复核与分支合入检查（2026-11-18）

用户授权：核对本地剩余代码，有问题先修正，通过后直接提交 v2.2.4，并检查其他尚未合入的分支。本轮代码提交：`29055f7f7d6e8067ef559c1646c8e6df00acd741`，已推送 origin/v2.2.4。

## 22 个文件的复核与修正

- Schema 为最小交互创建请求补齐可选 warehouseLayerCode，与 Java INTERACTIVE_CREATE_FIELDS 对齐；现有字段集合契约用例通过。
- 21 个测试文件适配当前固定版本读取、定义专用并发更新、构建策略、权限端口、Spring Bean 注册及数据库夹具。
- 发现并修正一处编译错误：StructureBuildCommand 第三项为 reason，显式策略应传第四项。保留“包含缺失上游”的业务测试，并补齐两个物理结构观测夹具。
- S10UnboundIntegratedImportTest 的反射构造器移除旧共享定义解析器参数；测试使用无引用的新维度、保留旧引用的维度，以及拒绝替换旧引用三种情形。测试名通过 GitNexus rename 定位重命名。保留规划/数据域权限与版本校验。

## 验证证据

本机隔离副本 /tmp/v224-pending-review-20261118，以 37628e99e 为代码基线，逐字节应用这 22 个文件。核对期间主分支增加 a6902c988，仅为文档；已核对业务源码未变。提交前再次比较隔离副本与主工作区这 22 个文件的字节内容。

| 检查 | 结果 |
|---|---|
| Maven 定向回归，全部 21 个目标测试类 | 294 PASS；0 failure / 0 error / 0 skipped，包含真实 PostgreSQL 与 Spring 上下文测试 |
| 之前 ModelSpecApplicationServiceTest 的 5 个 mock 基线错误 | 随正确的 compareAndSetDefinitionV2 接线修复；本类 90 项全部通过 |
| 测试源码编译契约 | PASS，按仓库 POM 保留 5 个已有、列明归属的编译豁免 |
| git diff --check | PASS |
| GitNexus 变更分析 | scope=all，22 文件、71 个已索引变更符号，LOW；数组数量与范围已核对，无 partial/truncated 标记 |

GitNexus 在主仓库重建到 37628e99e 后分析，测试文件修改前已运行 impact。部分 JUnit 及 classloader 资源引用为 UNKNOWN，通过注解/资源消费点检查及实际测试执行补证，没有把空调用集当成无影响。全局索引有固定解析/流程采样上限，不据此声称运行流穷举。

完整类列表和测试计数见 [测试结果](evidence/test-results.json)，关键原始结果见 [Maven 摘要](evidence/maven-summary.log)，图分析见 [变更分析](evidence/detect-changes.json)。完整开发日志在本机 /tmp/v224-pending-review-20261118.logs。JaCoCo 已生成报告；本轮不代表全仓测试、全模块覆盖率或 ARM64/线上验收。

复现：

```sh
review_dir=worklog/v2.2.4/sprint-109-202611-protocol-ui-review/it/reports/pending-changes-and-branches-20261118
TESTCONTAINERS_RYUK_DISABLED=true JAVA_TOOL_OPTIONS=-Dapi.version=1.44   mvn -o -f source/pom.xml -pl dts-platform -am -Dspotless.skip=true   "-Dtest=$(paste -sd, "$review_dir/evidence/test-classes.txt")"   -Dsurefire.failIfNoSpecifiedTests=false test
bash tests/test_platform_tests_compiled.sh
```

## 提交后的分支审查

检查基线为 29055f7f7，先刷新 origin，再读取本地 refs/heads 和远端实际存在的分支。共 92 个本地分支、12 个远端分支；9 个 ref 的祖先关系未合入，按相同分支头去重为 7 项。本地/远端同名同 SHA 的 refs 合并展示，临时 detached worktree、tag 和 origin/HEAD 不作为分支。

计数为“尚未进入祖先历史的提交数 / patch-id 非等价的非合并提交数”；它不能直接解释为待移植功能数量。其余已检查分支头都已处于 v2.2.4 祖先历史中。

| 未合入的分支引用 | 提交数 / 非等价数 | 核对结论 |
|---|---|---|
| `backup/local-b91205bdc` | 1 / 1 | 快照，逐块核对 |
| `docs/git-relay-dev-flow`, `origin/docs/git-relay-dev-flow` | 1 / 1 | 旧流程已替代 |
| `feat/s105-f8-t05-test-compile` | 1 / 1 | 改进版已在主线 |
| `wip/84-99-snapshot-20261116`, `origin/wip/84-99-snapshot-20261116` | 1 / 1 | 快照，逐块核对 |
| `origin/06patch` | 51 / 47 | 独立补丁线，需单独评审 |
| `origin/fix/remove-explanatory-text` | 2 / 2 | 页面文案差异，需单独评审 |
| `origin/release/1107-quality-dim-recovery` | 2 / 1 | 修复内容已覆盖 |

- backup/local-b91205bdc 与 wip/84-99-snapshot-20261116 是混合快照，文件相同/不同统计仅用于定位后续复核范围；不同并不等于遗漏，不能用快照替换现行实现。
- docs/git-relay-dev-flow 中关于远程开发测试和本机目录只读的内容已过时，按现行 AGENTS/CLAUDE 规则执行。
- feat/s105-f8-t05-test-compile 的目标由主线 84cb163c6 改进实现覆盖；本轮还实际运行了编译契约守卫。
- release/1107-quality-dim-recovery 的六份宏文件逐个 Git blob 完全相同，另一提交已由 git cherry 标为等价；无需重复合入恢复代码。
- origin/fix/remove-explanatory-text 的页面文案差异、origin/06patch 的独立补丁，以及两个快照剩余差异，仍需按各自业务范围单独评审。本轮保持这些分支和工作区原状。

详细 refs、分支头 SHA、非等价提交列表及判断依据见 [分支审查数据](evidence/branch-audit.json)。本轮完成本机代码验证、提交推送和只读分支审查；没有构建新镜像、部署或处理现场数据。
