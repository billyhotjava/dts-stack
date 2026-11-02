# S10 数据治理业务资产

按“规划 → 接入 → 建模 → 质量核对 → 应用 → 交付验收”组织。每个环节按项目管理（pjm）、设备（eqp）、财务（finance）、专利（patent）区分。

| 环节 | 资料 |
|---|---|
| [01-planning](01-planning/README.md) | 分类、数据域、过程、分层、集市、主题和模型归属 |
| [02-ingestion](02-ingestion/README.md) | 原始 Excel、接入 CSV、字段映射及转换工具 |
| [03-modeling](03-modeling/README.md) | 完整模型项目、模型字典和指标口径 |
| [04-quality](04-quality/README.md) | 数据画像、质量规则和待核对事项 |
| [05-applications](05-applications/README.md) | 当前大屏、候选应用及使用说明 |
| [06-delivery](06-delivery/README.md) | 正式导入包、来源清单、校验和及验收记录 |

## 当前交付

| 业务 | 模型源码 | 正式包 | 接入数据 | 当前大屏 |
|---|---|---|---|---|
| 项目管理 | [73 节点 / 53 可导入模型](03-modeling/pjm/dbt/) | [PJM](06-delivery/packages/pjm/pjm-dbt-model-20261020-r2-integrated.zip) | [10 表 / 155 行](02-ingestion/pjm/) | [12 张](05-applications/pjm/current/) |
| 设备 | [23 / 19](03-modeling/eqp/dbt/) | [EQP](06-delivery/packages/eqp/eqp-dbt-model-20261026-integrated.zip) | [4 表 / 187 行](02-ingestion/eqp/) | [2 张](05-applications/eqp/current/) |
| 财务 | [25 / 21](03-modeling/finance/dbt/) | [Finance](06-delivery/packages/finance/finance-dbt-model-20261026-integrated.zip) | [4 表 / 78 行](02-ingestion/finance/) | [4 张](05-applications/finance/current/) |
| 专利 | [7 / 6](03-modeling/patent/dbt/) | [Patent](06-delivery/packages/patent/patent-dbt-model-20261101-r3-integrated.zip) | [正式原表 / 100 行](02-ingestion/patent/README.md) | [专利数据中心](05-applications/patent/current/s10-patent-overview.json) |

合计 128 个 SQL 节点、99 个可导入模型、19 张 ODS、19 份接入 Excel、520 行基准数据、19 张当前大屏。项目管理另有两张候选屏，位于 drafts，不计入当前交付。规划、构建、部署、页面验收状态分别以记录为准。

## 使用顺序

1. 阅读规划，确定部门、数据域、过程和分析用途。建议编码不代替现场记录 ID。
2. 导入正式模型包，准备 ODS 结构，按列映射接入业务数据。
3. 构建下游模型，按数据画像、指标口径和质量规则核对。
4. 导入大屏，绑定现场数据库，验收筛选、明细和指标。
5. 记录发布版本、来源及实际验收结果。

当前模型项目与原 ZIP 保持字节一致，项目内 models、macros、tests、seeds 和配置保持完整。设备资料保留一套；专利仅保留正式原文件名，按字段映射接入。工程代码与历史输入移入 [技术目录](../_tools/datagovernance/README.md)。后续候选治理工作仍归 [Sprint108/F3](../../sprint108/features/F3-数据治理后续优化/README.md)，整理不改变实施范围。
