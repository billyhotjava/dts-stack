# v2.2.5 Sprint 队列

| Sprint | 目标 | Feature | 状态 |
|---|---|---|---|
| [Sprint 113](sprint-113-202612-protocol-gap-delivery/README.md) | 技术协议补齐及核心能力收口，承接原 Sprint 113、114、115 | F1 协议差距与交付、F2 模型工作台、F3 大屏权限、F4 数据集成与用友 ERP、F5 部门编码、F6 独立主数据 | **IN_PROGRESS**，源码已有交付，仍有功能缺口和待验收项 |

详细范围、原编号与四阶段状态见 [Sprint 113](sprint-113-202612-protocol-gap-delivery/README.md)，最新二轮复核（`4f6238c41` / 45 条 GAP）见 [二轮复核报告](sprint-113-202612-protocol-gap-delivery/review/20261202-v2-gap-review-4f6238c41.md)（一轮历史快照见 [20261202-feature-and-protocol-review.md](sprint-113-202612-protocol-gap-delivery/review/20261202-feature-and-protocol-review.md)），后续整改与验收见 [剩余工作](sprint-113-202612-protocol-gap-delivery/remaining-work.md)。

## 消化迁移与执行原则

1. **大模块之间不耦合，通过状态通信（State-Pull）**：各模块仅维护自身状态表，跨模块消费一律采用只读接口/状态拉取与变更序号，零跨库直写、零强耦合消息总线。
2. **功能先简单，满足协议要求即可**：优先复用现有架构与页面入口，零破坏性重写；严格不擅自修改正式 `imgversion.conf` 或远程部署环境。
3. **Feature 收口后集中测试**。历史实施中 Wave A 覆盖 F1–F4，Wave B 覆盖 F5–F6；二轮按 [剩余工作](sprint-113-202612-protocol-gap-delivery/remaining-work.md) 分 Wave R2-0（P0）、R2-1（P1 低成本修补）、R2-2（P1 深度闭环）与 R2-3（旧鲲鹏 `116.204.25.38` 正式构建与验收）推进。
