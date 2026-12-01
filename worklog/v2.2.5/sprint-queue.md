# v2.2.5 Sprint 队列

| Sprint | Feature | 本期目标 | Story / Task | 状态 |
|---|---|---|---|---|
| [Sprint 113](sprint-113-202612-protocol-gap-delivery/README.md) | [F1 协议差距快速补齐与交付](sprint-113-202612-protocol-gap-delivery/features/F1-协议差距快速补齐与交付/README.md) | 消化迁移 `v2.2.4/sprint-109/F1`，对照 `docs/req/dts.pdf` 与 `protocol-gap-review-20261110.xlsx` 的 29 条真实 GAP，按 4 个波次完成前后端真实编码、安全配置回收及全量 144 项 Jira 追溯收口 | 13 Story / 43 Task（含 39 编码实现 Task + 4 治理承接 Task，全量映射 144 PG/Jira） | IN_PROGRESS（D-01～D-06 已确认，按 Wave 0→3 推进编码） |

## 消化迁移口径说明

- 原 `v2.2.4/sprint-109/F1` 为 2026-11-10 建立的**静态 UI 原型评审** Feature（13 Story / 147 Task，明确不做后台实现）。
- 经过 `v2.2.4` 在 11 月的 266+ 个提交后，2026-12-01 对照 `docs/req/dts.pdf` 重新完成全条款核验，确认真实需要研发或实施补齐的 GAP 为 **29 条**（其中 **17 条**为平台/门户/安全代码与配置缺口，**12 条**为采购业务域实施、外部系统联调或非功能架构决策项）。
- `v2.2.5/sprint-113/F1` 沿用原 `S0–S12` 业务域分片结构，将 17 条产品代码/配置 GAP 精准收敛为 **39 个可执行前后端编码 Task**（含确切源码落点、Liquibase 迁移、API 契约、现有页面嵌入点与测试验收标准），将 12 条实施/外部/非功能 GAP 与原 S12 全部 49 项非界面事项收敛为 **4 个专项承接 Task**，同时通过 [全量追溯矩阵](sprint-113-202612-protocol-gap-delivery/features/F1-协议差距快速补齐与交付/assets/protocol-gap-task-matrix.csv) 保持全部 **144 项 PG/Jira** 100% 不断链。
