# F8-T05：测试白名单遗漏修复与 CI 守护

**状态**：IN_PROGRESS；**类型**：构建/测试；**优先级**：P0（M0 第一项）；**估算**：M
**负责人**：建模后端 + 构建负责人，人员待定
**依赖**：无；**消费方**：F8 其余任务、所有新增测试、F9-T01

## 目标

S104 整体评审 R4 已指出：`source/dts-platform/pom.xml` 中 `maven-compiler-plugin` 的 `testIncludes` 是白名单，不在名单内的测试从未被编译执行。按当前源码（`c9377b342`）统计，317 个建模测试类中有 55 个不在白名单里（按 Ant 通配规则逐条匹配；2026-10-13 复核更正，原写 96）；不限于建模，全平台 721 个测试类中有 204 个未编译（复杂度基线 B18），例如 `PlatformCapabilityResourceTest`。建模测试示例：例如 `ModelSpecSourceBindingLockIT`、`ModelReleaseCandidateLiquibaseIT`、`ModelingIdentityServiceTest`、`ModelAuthoringModelValidatorTest`。本任务修复这一点，并防止再次发生。

## 工作内容

1. **复核统计**：用脚本精确对比白名单与测试文件（含通配规则、`testExcludes`、surefire/failsafe 的配置），区分"未编译"和"已编译但被其他配置排除"两类。注意 `*IT` 可能另有执行方式，需确认后再下结论。
2. **决定修复方式**（评审后选一种）：
   - 方式 A：`dts-platform` 全部测试改为通配纳入（如 `**/*Test.java`、`**/*IT.java`），再用 `testExcludes` 显式排除确实不能运行的测试并注明原因；只纳入建模目录会留下约 150 个非建模测试继续不被编译；
   - 方式 B：保持白名单，把遗漏项逐个补入。
   推荐 A，因为白名单本身就是遗漏的来源。
3. **全量执行一次**：在构建目录用正式入口运行，记录新纳入测试的通过/失败情况。已知基线失败（评审 R4 提到 `DbtImplementationDraftServiceSecurityTest` 5 例、`ModelSpecStageGateServiceTest` 1 例 NPE；tbd §5 提到 `ModelMaterializationStartServiceIT` 缺少身份夹具）一并登记。
4. **失败处置**：本任务不负责修复全部失败。每个失败归入以下之一，并写明责任人：代码缺陷（转对应 Feature）、测试过期（转 F8-T04 改写或删除）、环境依赖（显式豁免并注明恢复条件）。
5. **CI 守护**：新增脚本检查，新增 `*Test.java`/`*IT.java` 未被编译配置覆盖时构建失败（对应 F0-T04 Z7）。首次上线时以本任务第 1 步得到的存量未编译清单作为显式豁免基线，豁免只减不增，否则守护会被存量测试立即阻断。

## 不做

- 不在本任务中修复业务缺陷。
- 不改 `dts-platform` 以外模块的测试配置；如发现同类问题，登记给对应负责人。

## 完成标准（DoD）

- [ ] 对比报告归档：`assets/测试白名单核对-<日期>.md`（未编译清单、已排除清单及原因）。
- [ ] 修复后的全量执行结果（SHA、命令、通过/失败/豁免数、失败原文）归档。
- [ ] 每个失败或豁免都有分类和责任人。
- [ ] CI 守护生效，并有一次故意新增未登记测试被拦截的记录。

## 风险与回退

一次性纳入大量测试可能让 CI 长时间变红。可以先纳入并把已知失败放进显式豁免清单，保证 CI 稳定，再按清单逐项消除；豁免清单只减不增。

## 实际结果

2026-10-15 在基线 `1386bc436` 上实施（IN_PROGRESS，编译级验证完成，全量 surefire 执行待补）：

- `source/dts-platform/pom.xml`：`testIncludes` 由 440 条白名单改为单个 `**/*.java`；
  单个 `<testExcludes>` 块保留 5 个 owned 豁免（`test-compile-exemptions.txt` 同步，守护脚本校验一致）。
- 全量 `test-compile`（`mvn -o -pl dts-platform test-compile`）**BUILD SUCCESS**；
  去掉排除项反证恰好 5 个文件失败（12 处错误），与豁免清单一一对应。
- 2026-04 cf5ff765 TODO 的 3 个旧排除项在当前基线编译通过且 9 个测试全过，已取消排除；
  另 2 个无匹配文件的死模式一并清理。`OpsServiceWarehousePlanTest` 在当前基线编译通过，无需交接。
- `tests/test_platform_tests_compiled.sh` 已加入 `tests/run-contract-tests.sh`，
  27 个契约测试全部通过；两种回退（未登记排除、恢复旧白名单）均实测可拦截。
- 证据：`assets/测试白名单核对-20261015.md`。
- 待补（DoD 剩余）：surefire 全量执行与新纳入失败分类、failsafe `*IT`、5 个豁免的 F8-T04 改写/删除。
