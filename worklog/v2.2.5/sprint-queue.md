# v2.2.5 Sprint 队列

| Sprint | 目标 | Feature | 当前四阶段状态（基线 `origin/v2.2.5 @ ab2ab9163` + Batch R6-2 文档校准） |
|---|---|---|---|
| [Sprint 113](sprint-113-202612-protocol-gap-delivery/README.md) | 技术协议补齐及核心能力收口，承接原 Sprint 113、114、115 | F1 协议差距与交付、F2 模型工作台、F3 大屏权限、F4 数据集成与用友 ERP、F5 部门编码、F6 独立主数据 | **STAGE1_DONE（G2 100% PASS；G3/G4 PENDING）**：阶段 1（全部 45 条 GAP 本地可交付代码/UI/脚本/7 套离线 dbt 包/16 条采购域质量规则/3 套采购域大屏/16 份正式交付文档底稿）已 100% 收口并通过本机验证；阶段 2（G3：`116.204.25.38` ARM64 正式构建与出包，因 SSH 临时不可达暂挂）、阶段 3（`/data/dts-stack` 容器部署）、阶段 4（G4：真机页面验收/外部系统与四库联调/500 QPS 实机压测/甲方书面确认与第三方安全测评签收）均**未执行 / PENDING** |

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
   - **仅剩未执行 / PENDING（G3 & G4）**：
     - **G3（阶段 2）**：待旧鲲鹏 `116.204.25.38` SSH 恢复后，在 `/opt/s10-stack/v2.2.5` 干净工作区按正式 `imgversion.conf` 完成 ARM64 正式构建与出包（并视用户确认决定是否纳入 F6 `dts-mdm` 正式标签）；
     - **G4（阶段 3–4）**：经用户确认后升级部署至 `/data/dts-stack`，随后进入真实 Chrome 95 / 360 / 奇安信页面验收、真机/真库/外部系统联调、500 QPS 实机压测、甲方书面口径确认（`PG-142`）、16 份文档与双套介质签收及第三方指定机构安全测评。
