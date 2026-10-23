# v2.2.3 待定（TBD）Feature

本目录存放已经规划、但决定暂不实施的 Feature。这里的内容不计入任何 Sprint 的 Task 数、估算、Gate 或完成统计。

重启某个 Feature 时：先把它移回目标 Sprint，按当时的源码重新做影响评审并重新编号，再决定首批范围；不能按推迟时的状态直接开工。

| Feature | 来源 | 推迟日期 | 推迟原因 | 重启条件（满足任一条） |
|---|---|---|---|---|
| [分库：platform 与 ingestion 独立数据库](分库-platform与ingestion独立数据库/README.md) | sprint107 F2（2026-10-22 新增，2026-10-23 改写为独立数据库） | 2026-10-23 | 客户没有服务间权限隔离、独立部署或单独备份的要求；当前卡点只是升级时的 Liquibase 死锁，已由 [sprint107 F2 升级迁移防死锁](../sprint107/features/F2-升级迁移防死锁/README.md) 在共享库上处理。分库需要在已升级站点再停机搬数据，回退无跨库事务保证，初估 30–52 人日，代价与收益不匹配 | 客户要求服务间权限隔离或审计；ingestion 需要单独部署或扩容；需要按服务单独备份和恢复；某次升级必须在 ingestion 运行的同时做 platform 的大迁移；下一个大版本做全新安装基线（新装不搬数据，但要接受两种布局并存的维护成本） |

## 分库 Feature 目录内容

| 文件 | 内容 | 原位置 |
|---|---|---|
| `README.md` | Feature 范围、决策 D06–D15、Task 清单 | `sprint107/features/F2-platform与ingestion迁移与数据层解耦/README.md` |
| `T01`–`T15` | 15 个 Task 描述 | 同上目录 |
| `设计与需求基线.md` | 独立数据库的目标、数据归属与评审输入 | `sprint107/assets/05-platform与ingestion解耦设计.md` |
| `需求与追溯.md` | R08–R15、追溯行、依赖与 Gate 记录、修订记录 | `sprint107/README.md` §3/§6/§7/§8/§10 |
| `测试条件.md` | TC41–TC68 | `sprint107/it/README.md` §6 |
| `非功能预算.md` | 分库预算 | `sprint107/assets/nfr-budget.md` F2 节 |
| `基线.md` | 2026-10-22、2026-10-23 两节基线 | `sprint107/it/baseline.md` F2 节 |
| `评审意见-20261023.md` | 推迟前对独立数据库方案的评审意见 | 新增 |

其他说明：

- 账本 C17–C34 是已采集的事实，按“只追加”的规则留在 [sprint107 README §5](../sprint107/README.md#5-context-ledger)；其中“影响/消费方”列里的 `F2/Txx` 指本目录的原编号。
- 最早的同库方案（独立跟踪表 + 按文件名引导历史，再分 schema/角色）见提交 `620412990` 中的 sprint107 F2 版本。
- 本目录只有规划文档，没有对应的代码、配置、构建或部署改动。
