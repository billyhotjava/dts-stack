# CEPRI · 海上风电智能化数据与模型训练平台

## [Sprint 1 · RES 手动导入、追溯与分析](sprint-1-202612/README.md)

2026-12-15 编制 · DRAFT · 建议 4 周，起止日期和实际容量待确认。

本期覆盖设计数据离线接入。**由用户手动选择文件并确认入库**，平台完成校验、执行、追溯和分析。先核对单份，再比较两份，最后验收整批。

[任务总表](sprint-1-202612/tasks.md) · [验收册](sprint-1-202612/it/README.md) · [实施方案](phase1/第一阶段实施方案.md)

| Feature | Story | Task | 人日 | 状态 |
|---|---:|---:|---:|---|
| [F1 风电变量标准与算例管理](sprint-1-202612/features/F1-风电变量标准与算例管理/README.md) | 2 | 6 | 7.5 | IN_PROGRESS |
| [F2 手动上传与解析核对](sprint-1-202612/features/F2-手动上传与解析核对/README.md) | 2 | 8 | 11 | IN_PROGRESS |
| [F3 确认入库与批次恢复](sprint-1-202612/features/F3-确认入库与批次恢复/README.md) | 3 | 13 | 22 | DRAFT |
| [F4 质量报告与来源追溯](sprint-1-202612/features/F4-质量报告与来源追溯/README.md) | 2 | 6 | 8.5 | IN_PROGRESS |
| [F5 算例分析与受控导出](sprint-1-202612/features/F5-算例分析与受控导出/README.md) | 3 | 11 | 18.5 | DRAFT |

5 个 Feature、12 个 Story、44 个 Task，粗估 67.5 人日。其中 IN_PROGRESS 分别为 3、4、8 项，DRAFT 分别为 2、8、36 项。业务账号、隔离目标、字典版本和事务契约是首批依赖。已有部分源码及离线测试，正式构建、部署、真实业务验收均待验证。
