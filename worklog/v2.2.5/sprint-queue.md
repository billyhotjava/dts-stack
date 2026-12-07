# v2.2.5 Sprint 队列

| Sprint | 目标 | Feature | 协议基线与产品实施状态 |
|---|---|---|---|
| [Sprint 113](sprint-113-202612-protocol-gap-delivery/README.md) | 技术协议补齐及核心能力收口，承接原 Sprint 113、114、115 | F1 协议差距与交付、F2 模型工作台、F3 大屏权限、F4 数据集成与用友 ERP、F5 部门编码、[F6 通用主数据管理子系统](sprint-113-202612-protocol-gap-delivery/features/F6-独立主数据模块/README.md)、[F7 PG 结果同步达梦](sprint-113-202612-protocol-gap-delivery/features/F7-PostgreSQL结果同步达梦/README.md)、[F8 模型变更联动与独立试算](sprint-113-202612-protocol-gap-delivery/features/F8-模型变更联动与独立试算/README.md)、[F9 OpenMetadata 与 DTS 分工落地](sprint-113-202612-protocol-gap-delivery/features/F9-OpenMetadata与DTS分工落地/README.md) | **协议基线阶段 1 主体完成**。25.38 曾按 `066c2e8b9` 部署 7 个应用镜像，待制作整套安装介质和完成现场验收。其余缺口见 [三轮复核](sprint-113-202612-protocol-gap-delivery/review/20261204-v3-architecture-gap-review-9bb2c8bf4.md)。**F6 为 IN_PROGRESS**，S1–S7 为服务和查询基础，S8–S13 按对象定义、记录审核、来源质量、归并、分发和跨域验收推进。S8 退出测试对象，首期用两个域的不同对象验证配置化闭环。S14 完成子菜单、对象独立页面和审批接口（本机）。S15–S21 承接 `G-12`–`G-23`（7 个 Story、28 个 Task，跨期），首期推进 S15 在线自动取号。`G-24` 由 S10/S11 承接，`G-25` 由 S14/T03 承接，`G-26`–`G-30` 为候选，`G-31` 为非目标。**F7 为 DRAFT**，3 个 Story、10 个 Task，待达梦实库验证与实施。**F8 为 DRAFT**，3 个 Story、9 个 Task，待 6 项决策确认与存量盘点。**F9 为 IN_PROGRESS**，5 个 Story、19 个 Task，定时同步和字段探查展示已接入，待真实 OpenMetadata 联调与血缘对比。 |

详细范围与原编号见 [Sprint 113](sprint-113-202612-protocol-gap-delivery/README.md)；当前全量基线对账与待执行清单见 [剩余工作](sprint-113-202612-protocol-gap-delivery/remaining-work.md)；全套 16 份正式交付文档索引见 [docs/delivery-v2.2.5/README.md](../../docs/delivery-v2.2.5/README.md)；历史审计存档见 [二轮复核报告（`4f6238c41`）](sprint-113-202612-protocol-gap-delivery/review/20261202-v2-gap-review-4f6238c41.md) 与 [一轮复核快照（`a3f9ebb94`）](sprint-113-202612-protocol-gap-delivery/review/20261202-feature-and-protocol-review.md)。

## 消化迁移与执行原则

1. **大模块之间不耦合，通过状态通信（State-Pull）**：各模块仅维护自身状态表，跨模块消费一律采用只读接口/状态拉取与变更序号，零跨库直写、零强耦合消息总线。
2. **功能先简单，满足协议要求即可**：优先复用现有架构与页面入口，零破坏性重写；严格不擅自修改正式 `imgversion.conf` 或远程部署环境。
3. **Feature 收口后集中测试**。
   - **已完成（G2 阶段 1 本机源码、测试、离线包与文档底稿 — 100% DONE）**：
     - 一轮基线与功能补齐：`f47a5f25e`–`4f6238c41`；
     - 二轮文档基线对齐：`01d6180f1`；
     - Wave R2-0 P0 + Batch A P1：`5f8ee964d`；
     - Batch B Wave R2-1 P1：`0e0df46c8`；
     - Batch C Wave R2-2 P1：`96d1e7b9a`；
     - Batch D Wave R2-2 P1：`8924551d0`；
     - Round 3 Batch 1 P0/P1 接线与 PJM r8 重打包：`4cfd63680`；
     - Round 3 Batch 2 P1/P2 与 `GAP-24` 多库方言：`c6fcc9eab`；
     - Batch R4-1 剩余代码与采购域离线 dbt 包（`GAP-30/32/34B/18/31/21` + `procurement` r1）：`d413da9a8`；
     - Batch R5-1 最终代码/HA-LB/MDM 容器打包/在线帮助/16 条采购域质量规则（`GAP-32/35/26/27/04/01/05/06/T067`）：`b226dfb35`；
     - Batch R5-2 正式交付文档补齐与台账同步（`5653d35e3`）：全套 16 份正式交付文档底稿（`docs/delivery-v2.2.5/01..16`）与 144 项 `protocol-gap-task-matrix.csv` 全量对账；
     - Batch R6-1 对抗审计 P0/P1 代码加固（`ab2ab9163`）：86 文件覆盖 `dts-admin`/`dts-analytics`/`dts-ingestion`/`dts-platform`/`dts-platform-webapp` 的 RLS/脱敏/受控写入/采集连接器/图形编排与质量治理深度加固；
     - Batch R6-2 对抗审计文档、压测四场景与台账校准：`07`/`03`/`13`/`14`/`16`/Sprint 113 `README` & `remaining-work` & CSV 一致性同步并通过 0 断链校验。
   - **未闭合（截至 `9bb2c8bf4`）**：
     - **阶段 1**：三轮复核 R3-01～R3-09（GAP-09/21 现场缺陷、GAP-12 沙箱运行条件、GAP-26/27 多副本定时任务、F6 正式配置等）；
     - **G3**：在 `/opt/s10-stack/v2.2.5` 干净工作区按同一 SHA 与 `imgversion.conf` 构建全部镜像（含 `dts-mdm`）、整套交付包与双套光盘介质；
     - **G4**：经用户确认后以整套正式包升级 `/data/dts-stack`，再完成 Chrome 95 / 360 / 奇安信全量验收、外部系统与四库联调、500 QPS 实机压测、甲方书面口径确认（`PG-142`）、文档与介质签收及安全测评。
