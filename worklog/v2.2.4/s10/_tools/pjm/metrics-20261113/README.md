# PJM 指标开发回归

对隔离 dbt 项目执行 test_metrics.py；PJM_METRIC_PROJECT 指向已编译和构建的项目，PJM_METRIC_PG 指定隔离 PostgreSQL 容器。
覆盖有效样本加权平均、分母、全量及截至期末存量、缺失评分、风险权重、73 个模型物理列兼容和三屏筛选矩阵。
数据库调用始终 READ ONLY。Python 仅用于开发验证，不作为现场运行依赖。
包内两个业务公式测试沿用现有 WARN 策略；交付前要求实际结果全部 PASS。
