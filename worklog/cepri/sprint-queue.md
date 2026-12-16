# CEPRI · 海上风电智能化数据与模型训练平台

## [Sprint 1 · RES 手动导入、追溯与分析](sprint-1-202612/README.md)

**目录**　`worklog/cepri/sprint-1-202612`
**状态**　IN_PROGRESS。F1～F6 已进入实现及验证，详细结果见[开发验证](sprint-1-202612/it/developer-checks.md)。业务操作、硬件联调与正式发布待验。
**目标**　设计工程师手动选取 RES、核对后确认入库；数据管理员能查结果和原始行；分析人员能对比算例并按权限导出。
**依赖**　复用既有离线文件接入向导、显式密级上传、加密暂存与原值回查、受管写入、标准包与任务执行历史，不另建平行入口。

[任务总表](sprint-1-202612/tasks.md) · [验收册](sprint-1-202612/it/README.md) · [基线](sprint-1-202612/it/baseline.md) · [实施方案](phase1/第一阶段实施方案.md)

| Feature | Story | Task | 人日 | 里程碑 | 状态 |
|---|---:|---:|---:|---|---|
| [F1 风电变量标准与算例管理](sprint-1-202612/features/F1-风电变量标准与算例管理/README.md) | 2 | 8 | 8.5 | M1 | IN_PROGRESS |
| [F2 手动上传与解析核对](sprint-1-202612/features/F2-手动上传与解析核对/README.md) | 2 | 9 | 11.5 | M1 | IN_PROGRESS |
| [F3 确认入库与批次恢复](sprint-1-202612/features/F3-确认入库与批次恢复/README.md) | 3 | 13 | 22.5 | S1→M1，S2/S3→M2 | IN_PROGRESS |
| [F4 质量报告与来源追溯](sprint-1-202612/features/F4-质量报告与来源追溯/README.md) | 2 | 6 | 8.5 | M2 | IN_PROGRESS |
| [F5 算例分析与受控导出](sprint-1-202612/features/F5-算例分析与受控导出/README.md) | 3 | 11 | 19.5 | M2 | IN_PROGRESS |
| [F6 交互式开发工作台与海光计算节点管理](sprint-1-202612/features/F6-交互式开发工作台与海光计算节点管理/README.md) | 3 | 12 | 23 | M3 | IN_PROGRESS |

**统计**　READY=0，IN_PROGRESS=45，DONE=14，BLOCKED=0，DRAFT=0。合计 59 项 / 约 93.5 人日（M1/M2 RES 主线 47 项 / 70.5 人日；M3 交互式工作台与海光节点管理 12 项 / 23 人日）。
**执行顺序**　第 1 周确认契约与项目隔离 → 第 2 周 M1 单文件入库 → 第 3 周修订与追溯 → 第 4 周 M2 对比、批次与全量回归。F6 已进入本机开发验证，23 人日为 M3 候选估算，待确认硬件、离线交付与验收责任后独立排期。
**关键决策**　[七项客户需求](sprint-1-202612/assets/customer-scope.md)中本期部分覆盖 D1，并增补海光算力与交互式工作台底座（F6）。字典以标准包结构化映射为唯一来源（ADR-01）；单文件单事务、只追加、不扩列（ADR-03）；时序查询绕开 `dts-analytics` 2,000 行上限（ADR-04）；指标模板列为非目标（ADR-05）；节点档案与卡位由 `dts-platform` 持有、`dts-admin` 提供管理界面（ADR-08）；海光 BW100 底座采用 JupyterHub + Lab 4/Notebook 7 ，现场无 K8s，由平台自管多节点 Docker 并唯一分配卡位（ADR-09），本期暂不设密级拦截但保留用户隔离与配置化抓手（ADR-10）。
**已知风险**　本机开发栈与 v2.2.5 分时使用。M1 专用表已预建，项目独占映射、业务账号授权写入和拒写证据仍待核实。生产文件体量未知，现有解析上限约 10,582 行。M3 工作台准入、切换语义和交付输入见 [Sprint Gate Registry](sprint-1-202612/README.md#gate-registry)。
