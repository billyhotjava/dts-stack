# CEPRI · 风电设计仿真离线交付

RES 文件接入完成解析、受管入库和修订生效。使用独立导入的大屏实例和治理模型时，再用 dbt 把项目数据加工为明细、通道统计和大屏数据集。现有离线接入页可以直接做入库核对、曲线分析和原件追溯。

| 交付 | 文件与用途 |
|---|---|
| 接入后绑定 | [bind-res-input.sql](02-ingestion/res/bind-res-input.sql) 将项目专用表和生效修订登记接为 dbt 来源 |
| dbt 工程 | [dbt_project.yml](03-modeling/res/dbt/dbt_project.yml) 及同目录 models、tests |
| 大屏实例 | [cepri-res-simulation.json](05-applications/res/current/cepri-res-simulation.json) 支持「数据大屏 → 从文件新建」，导入时绑定数仓 |
| 导入包与验证 | [模型 ZIP](06-delivery/packages/res/cepri-res-dbt-model-v1.zip) · [来源绑定与验证说明](06-delivery/packages/res/README.md) |

JSON 与 ZIP 可独立导入。两份文件按一个 RES 项目交付，实例使用其 ADS 数据和现有 DTS 数据源授权。
