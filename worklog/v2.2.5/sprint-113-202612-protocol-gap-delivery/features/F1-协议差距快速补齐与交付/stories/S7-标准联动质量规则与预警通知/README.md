# S7：数据标准联动质量规则与预警通知

- **归属**：[F1 协议差距快速补齐与交付](../../README.md)（消化迁移自原 `v2.2.4/sprint-109/F1/S7`）
- **编码波次**：**Wave 2 / Wave R2-1**
- **状态**：`STAGE1_DONE（基线 origin/v2.2.5 @ 83ef41ca3，阶段 1 源码/本机测试/文档已完成；阶段 2–4 远程构建、部署与现场验收 PENDING）`
- **涉及协议条款**：`2.3.2.6-1`（PDF p.8，GAP-17）、`2.3.2.6-2`（PDF p.8，GAP-18）、`2.3.2.6-3`（PDF p.8，GAP-39）、`2.3.2.6-4`（PDF p.8，GAP-40）

## 解耦与极简设计（原则一 + 原则二）

- **标准模块不依赖质量模块**：`DataStandard` 只负责维护自身版本与字段约束；质量模块通过**读取标准最新版本号**自动识别变更并同步自身质量规则（零反向事件推送）。
- **质量模块不推送通知模块**：质量检查失败时仅更新自身运行/预警状态（`alert_status=OPEN` + `owner_login`），工作台待办与站内通知铃铛通过**读状态**展示预警给责任人。

## 本期编码 Task（3 Tasks）

| Task | 原事项 / Jira | 协议条款 | 内容 | 状态 |
|---|---|---|---|---|
| [T01](T01-数据标准一键生成与变更自动同步质量规则.md) | `PG-044` / [S10DC-290](https://jira.yuzhicloud.com/browse/S10DC-290)（联动 `PG-126` / [S10DC-372](https://jira.yuzhicloud.com/browse/S10DC-372)） | `2.3.2.6-1`、`2.3.2.6-3` (p.8) | 按标准一键生成与拉取同步质量规则，移除规则 SQL 硬编码 `LIMIT 1000` 并补齐顶层 `LIMIT` 精确计数防护 | IN_PROGRESS（P1 二轮复核复开 · GAP-17 & GAP-39） |
| [T02](T02-质量检查失败主动预警通知责任人.md) | `PG-045` / [S10DC-291](https://jira.yuzhicloud.com/browse/S10DC-291) | `2.3.2.6-2` (p.8) | 质量失败标记责任人预警状态（供工作台与通知铃铛拉取），复检通过自动关闭 | STAGE1_DONE（GAP-18 已转待正式验收） |
| [T03](T03-质量问题自动派单至责任人与被指派人处理闭环.md) | `PG-127` / [S10DC-373](https://jira.yuzhicloud.com/browse/S10DC-373) | `2.3.2.6-4` (p.8) | 质量失败自动派单填充 `owner` 与 `assignedTo`，放开被指派人提交/关闭接口鉴权并收口字段白名单与密级校验 | TODO（P1 · Wave R2-1 · GAP-40） |

## 保留追溯的已具备待验收项

`PG-126`（`S10DC-372` 质量报告，二轮复核因 `LIMIT 1000` 计数失真联动归入 `S7/T01` 修复）、`PG-127`（`S10DC-373` 问题处理单，二轮复核已升级为新增 `S7/T03`）。

## 2026-12-02 二轮复核差距与整改方案（基线 4f6238c41）

对照 `protocol-gap-review-20261202.xlsx` 与源码基线 `v2.2.5 @ 4f6238c41`，本 Story 由 2 Task 扩充为 **3 Task**，坚持 **State-Pull 零耦合、极简实现、Feature 统一测试**三大原则：
- **已转待正式验收**：`T02`（GAP-18）责任人预警状态维护与复检自闭环源码无新增阻断缺陷，转入阶段 2–4 正式验证。
- **P1 复开**：`T01`（GAP-17 & GAP-39，关联 `PG-044` / `PG-126`），因 `QualityRuleStandardSyncService` 在规则 SQL 拼接 `LIMIT 1000` 与 `QualityDatasetStatementExecutor` 直接包 `SELECT count(*)` 冲突，导致超 1,000 行违规被截断却标 `EXACT`，需移除生成 `LIMIT`、加 JSqlParser 顶层 `LIMIT` 防护并自动刷新存量派生规则。
- **P1 新增（Wave R2-1）**：`T03`（GAP-40 / `PG-127`），修复 `QualityRunAuditCoordinator` 未落 `assignedTo` 与 `GovernanceResource` 注解拦截普通被指派人提交处理的 403 阻断。
