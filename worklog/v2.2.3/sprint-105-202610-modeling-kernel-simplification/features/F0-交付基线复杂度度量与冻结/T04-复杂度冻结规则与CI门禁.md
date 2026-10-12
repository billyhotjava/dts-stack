# F0-T04：复杂度冻结规则与 CI 门禁

**状态**：DRAFT；**类型**：工具开发；**优先级**：P0；**估算**：S
**负责人**：建模后端，人员待定
**依赖**：F0-T01；**消费方**：全部 Feature

## 目标

重构期间，"不再变复杂"要由机器保证，而不是靠评审记忆。

## 规则

| 规则 | 实现 | 例外流程 |
|---|---|---|
| Z1 `service/modeling`、`domain/modeling` 不得新增以 Status/State/Stage/Phase 结尾的 enum | ArchUnit 或脚本比对白名单 | 白名单文件改动需架构师审批 |
| Z2 `web/rest` 不得新增建模 Resource 类；现有 Resource 不得新增映射，F7 目标资源除外 | 脚本比对 T01 产出的端点清单 | 同上 |
| Z3 Liquibase 不得新增 `modeling_*` 表（S105 只允许补列，见 ADR A2） | changelog 解析 | 同上 |
| Z4 新增类不得以 `*Reconciler`、`*Intent*`、`*Gate` 命名（F2 统一判定核心除外） | ArchUnit | 同上 |
| Z5 单个新文件不超过 800 行；已有超大文件不得继续增长 | 脚本 | 拆分 PR 例外 |
| Z6 系统路径（派发、对账、回调、恢复）调用候选单迁移时，不得把候选单 `version` 作为期望版本（S104 tbd 阶段 0） | ArchUnit 或静态扫描 | 现存调用点列入白名单，随 F3-T01 逐个移除 |
| Z7 新增的 `*Test.java`/`*IT.java` 必须能被 `testIncludes` 覆盖（S104 整体评审 R4） | 脚本比对 pom | 无例外 |

## 工作内容

1. 实现上述规则（Z1–Z7），接入 `lefthook.yml` 的 pre-push（本地快速）以及 CI（全量）。
2. 白名单文件 `config/modeling-complexity-allowlist.*` 初始化为当前基线，每项附说明。
3. 违规时输出可执行的提示，例如"请改用 Checks，见 F2-T03"。

## 完成标准（DoD）

- [ ] 在临时分支上分别违反 Z1–Z7，CI 全部拦截，记录截图或日志。
- [ ] 当前基线 `c9377b342` 全部通过。
- [ ] 白名单的变更须经 CODEOWNERS 审批（或团队等价机制）。

## 风险与回退

规则过严会阻塞正常的缺陷修复。紧急缺陷可以走白名单加注释并限期移除，不允许直接关闭规则。

## 实际结果

NOT_RUN。
