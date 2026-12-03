# v2.2.5 工作目录

`v2.2.5` 是基于 `v2.2.4` 拉出的**协议快速补齐与核心工作台收口开发分支**，目标是在保留现有平台完整菜单、页面与稳定底座的前提下，集中补齐技术协议真实 GAP（Scope A）以及 `v2.2.4` 遗留核心 Feature（Scope B：模型工作台重构、大屏数据权限收口、数据集成与用友 ERP 收口、全平台统一部门编码、独立主数据模块）。

## 分支与需求基线

- **源基线**：从 `origin/v2.2.4` @ `fbd17d9950f5cfc1040d101bf2b037a3fe40a2aa` 原样拉出（`main` 已同步对齐同一基线）。
- **当前远端基线（阶段 1 源码/测试/离线包/文档底稿 — G2 100% DONE）**：`origin/v2.2.5` @ **`ab2ab9163`**（在 `b226dfb35` 与 `5653d35e3` 全套 **16 份正式交付文档底稿** 基础上完成 **Batch R6-1 对抗审计 P0/P1 加固**，叠加 **Batch R6-2 文档/脚本规范/台账校准**）。自二轮复核基线 `4f6238c41` 以来，已连续完成全部 11 轮提交：`01d6180f1`、`5f8ee964d`、`0e0df46c8`、`96d1e7b9a`、`8924551d0`、`4cfd63680`、`c6fcc9eab`、`d413da9a8`、`b226dfb35`、`5653d35e3`、`ab2ab9163` 及 Batch R6-2 校准，全部 45 条 GAP 的本机可交付源码、UI、Schema、脚本、7 套离线 dbt 模型包（含 `pjm` r8 重打包 + `procurement` r1 + 16 条采购域质量规则 + 3 套采购域驾驶舱，`verify-delivery-manifest.sh` `checked=383 missing=0 mismatches=0`）及 16 份正式交付文档底稿均已 100% 收口并通过本机验证。
- **协议原件**：[docs/req/dts.pdf](../../docs/req/dts.pdf)（18 页扫描件，共 125 条原文条款，SHA-256 `4146fa231e6b272a77bbd2760c20cce18d799d6effaeea5f5894d53f286f7176`）。
- **真实 GAP 清单**：[worklog/v2.2.5/req/protocol-gap-review-20261202.xlsx](req/protocol-gap-review-20261202.xlsx)（2026-12-02 复核版，含 125 条原文、45 条真实 GAP 与 144 项 Jira/PG 跟踪）。
- **历史溯源**：消化迁移自 `worklog/v2.2.4/` 下的 `sprint-109`（`F1/F2/F3/F4/F5`）、`sprint-110`（`F9/F10`）与 `sprint-112`（`F1`）。

## v2.2.5 三大核心开发原则（用户确认，全局硬约束）

1. **大模块之间不耦合，通过状态通信**：每个大模块只维护和更新**自身领域状态**，严禁跨模块直接写表、硬推送通知/待办或引入事件总线强绑定；其他模块统一通过**按需查询/拉取对方状态**完成通信。
2. **功能先简单，满足协议要求即可**：严禁过度设计；优先复用现有库、现有表和现有页面，采用最小表结构、最小交互闭环、零重型新中间件方案，先稳妥满足协议与验收要求。
3. **做完一个 Feature 才统一测试**：编码阶段专注高效率连续交付，待整个 Feature 编码收口后集中执行编译、单元测试、PostgreSQL 集成测试与 Chrome 95 legacy 构建验证。

## 目录索引

- [Sprint 队列](sprint-queue.md)
- [Sprint 113：协议补齐与核心能力收口（F1–F6）](sprint-113-202612-protocol-gap-delivery/README.md)
- [Sprint 113 剩余工作与四阶段验收条件（基线 `ab2ab9163` + R6-2 文档校准）](sprint-113-202612-protocol-gap-delivery/remaining-work.md)
- [Sprint 113 二轮代码与协议复核历史存档（`4f6238c41` / 45 条 GAP）](sprint-113-202612-protocol-gap-delivery/review/20261202-v2-gap-review-4f6238c41.md)
- [Sprint 113 一轮复核历史快照（`a3f9ebb94`）](sprint-113-202612-protocol-gap-delivery/review/20261202-feature-and-protocol-review.md)
- [协议真实 GAP 清单（Excel）](req/protocol-gap-review-20261202.xlsx)
- [v2.2.5 全套 16 份正式交付文档与验收资产总索引](../../docs/delivery-v2.2.5/README.md)

## 工程与发布边界（四阶段真实状态）

1. **开发/构建/部署边界**：所有编码、Feature 级集中测试与 `commit & push` 在本机完成；`v2.2.5` 鲲鹏 ARM64 正式镜像与交付包在旧鲲鹏 `116.204.25.38`（同步构建目录 `/opt/s10-stack/v2.2.5`，纯部署目录 `/data/dts-stack`）从干净工作区按 `imgversion.conf` 构建；部署、升级与修改正式 `imgversion.conf` 须经用户确认。
2. **不破坏现有完整界面**：新增能力优先以页签、抽屉、弹窗或按钮嵌入现有页面，保留现有正式菜单和全部既有页面，严格保持 Chrome 95 兼容（`LEGACY_BROWSER_BUILD=1`）。
3. **四阶段分别报告（截至 `ab2ab9163` Batch R6-1 + Batch R6-2 16 份正式交付文档校准）**：
   - **阶段 1（源码、本机测试、离线包与文档底稿 — G2）**：**100% DONE（PASS）**。`01d6180f1` → `ab2ab9163` 全部 11 轮提交（含 Batch R5-2 16 份正式交付文档与 Batch R6-1 对抗审计加固）、Batch R6-2 文档校准、7 套离线 dbt 模型包（含 `pjm` r8 重打包与 `procurement` r1 + 16 条采购域质量规则 + 3 套采购域驾驶舱，`checked=383 missing=0 mismatches=0`）均已完成并通过本机验证。
   - **阶段 2（远程鲲鹏 `116.204.25.38` ARM64 正式构建与出包 — G3）**：**未执行 / PENDING**（此前仅旧提交 `f5e0ddae3` 产过 `dts-patch-20261202-v225-r2`；`4f6238c41`～`ab2ab9163` 及 R6-2 文档均未在 ARM64 正式构建；`116.204.25.38` SSH 临时不可达，待主机恢复后同步 `origin/v2.2.5` 按正式 `imgversion.conf` 构建出包）。
   - **阶段 3（`116.204.25.38:/data/dts-stack` 容器部署 — G4 前置）**：**未执行 / PENDING**（待主机恢复、完成阶段 2 正式出包并经用户确认后执行升级部署与存量 Keycloak `S10` realm 安全加固）。
   - **阶段 4（真实页面与业务验收 — G4）**：**未执行 / PENDING**（含真实 Chrome 95 / 360 / 奇安信浏览器走查、真机/真库/外部系统联调、500 QPS 实机压测、甲方书面口径确认 `PG-142`、16 份正式文档纸质 1 套 + 光盘 2 套评审签收与第三方指定机构离线/在线安全测评）。
