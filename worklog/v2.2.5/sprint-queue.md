# v2.2.5 Sprint 队列

| Sprint | 目标 | Feature | 当前四阶段状态（基线 `origin/v2.2.5 @ c6fcc9eab` + 采购域 r1 离线包） |
|---|---|---|---|
| [Sprint 113](sprint-113-202612-protocol-gap-delivery/README.md) | 技术协议补齐及核心能力收口，承接原 Sprint 113、114、115 | F1 协议差距与交付、F2 模型工作台、F3 大屏权限、F4 数据集成与用友 ERP、F5 部门编码、F6 独立主数据 | **IN_PROGRESS**：阶段 1（Wave R2-0～R2-2 与 Round 3 源码/单测/离线包）已收口；阶段 2（`116.204.25.38` ARM64 正式构建，因 2026-12-02 晚 SSH 临时不可达暂挂）、阶段 3（`/data/dts-stack` 部署）、阶段 4（真实页面与业务验收/甲方口径确认/外部联调/14 份正式文档/外部安全测评）均**未执行 / PENDING** |

详细范围与原编号见 [Sprint 113](sprint-113-202612-protocol-gap-delivery/README.md)；当前全量基线对账与待执行清单见 [剩余工作](sprint-113-202612-protocol-gap-delivery/remaining-work.md)；历史审计存档见 [二轮复核报告（`4f6238c41`）](sprint-113-202612-protocol-gap-delivery/review/20261202-v2-gap-review-4f6238c41.md) 与 [一轮复核快照（`a3f9ebb94`）](sprint-113-202612-protocol-gap-delivery/review/20261202-feature-and-protocol-review.md)。

## 消化迁移与执行原则

1. **大模块之间不耦合，通过状态通信（State-Pull）**：各模块仅维护自身状态表，跨模块消费一律采用只读接口/状态拉取与变更序号，零跨库直写、零强耦合消息总线。
2. **功能先简单，满足协议要求即可**：优先复用现有架构与页面入口，零破坏性重写；严格不擅自修改正式 `imgversion.conf` 或远程部署环境。
3. **Feature 收口后集中测试**。
   - **已完成（阶段 1 本机源码与验证）**：Wave A/B（`f47a5f25e`–`4f6238c41`）、文档基线对齐（`01d6180f1`）、Wave R2-0 + Batch A（`5f8ee964d`）、Batch B（`0e0df46c8`）、Batch C（`96d1e7b9a`）、Batch D（`8924551d0`）、Round 3 Batch 1（`4cfd63680`，含 PJM r8 重打包）、Round 3 Batch 2（`c6fcc9eab`，含 `GAP-24` 多库方言与驱动推断），以及采购域离线 dbt 交付包（`procurement-dbt-model-20261202-r1-integrated.zip`）。
   - **未执行 / PENDING（Wave R2-3）**：待旧鲲鹏 `116.204.25.38` SSH 恢复后，在 `/opt/s10-stack/v2.2.5` 按正式 `imgversion.conf` 完成 ARM64 正式构建与出包，经用户确认后升级部署至 `/data/dts-stack`，随后进入阶段 4 现场联调、口径定版、压测与安全测评验收。
