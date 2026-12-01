# v2.2.5 Sprint 队列

| Sprint | Feature | 来源与承接范围 | 本期目标 | 编排波次 | 状态 |
|---|---|---|---|---|---|
| [Sprint 113](sprint-113-202612-protocol-gap-delivery/README.md) | [F1 协议差距快速补齐与交付](sprint-113-202612-protocol-gap-delivery/features/F1-协议差距快速补齐与交付/README.md) | Scope A（`v2.2.4/sprint-109/F1` + 29 条真实 GAP） | `S0–S11`（39 编码 Task）已完成阶段一验证并推送 `e4ef1953a`；`S12`（采购域三主题资产 + 14 份正式交付文档 + 安全/信创/压测/外部联调台账）阶段一工程资产已交付 | **Wave A (Subagent A1)** | STAGE1_DONE（外部联调/现场测评/客户签收待现场完成） |
| [Sprint 114](sprint-114-202612-core-workbench-closure/README.md) | [F2 模型工作台界面优化与重构](sprint-114-202612-core-workbench-closure/features/F2-模型工作台界面优化与重构/README.md) | Scope B（`v2.2.4/sprint-109/F4` 剩余编码项 + `F3` 关联复核） | 完成 `S1/T02–T03` 列表列重组与 `updatedAt` 排序、`S2/T01–T02` 工具栏/行操作<=3与详情页更多操作、`S3/T01–T03` 按动作批量部署/发布/真删除操作条、`S4/T01–T02` 详情页 5 卡头部与导航去重 | **Wave A (Subagent A2)** | STAGE1_DONE |
| [Sprint 114](sprint-114-202612-core-workbench-closure/README.md) | [F3 大屏数据权限 PJM 对照与存量转换](sprint-114-202612-core-workbench-closure/features/F3-大屏数据权限PJM对照与存量转换/README.md) | Scope B（`v2.2.4/sprint-109/F5/S4/T03` 唯一剩余代码项） | 补齐 PJM 业务部门名到标准 `deptCode` 精确映射与分子分母重算（43.75% 种子验证）及 `dts-analytics` 存量大屏 `= {{deptVar}}` → `IN ({{deptVar}})` 预览/幂等应用/版本回退引擎 | **Wave A (Subagent A3)** | STAGE1_DONE |
| [Sprint 114](sprint-114-202612-core-workbench-closure/README.md) | [F4 数据集成可靠性与用友 ERP 引擎收口](sprint-114-202612-core-workbench-closure/features/F4-数据集成可靠性与用友ERP引擎收口/README.md) | Scope B（`v2.2.4/sprint-109/F2` + `sprint-110/F9` 剩余代码缺口） | 核验并收口 `F9` `H07` `recordPath` 显式报错与离线 OPM 工具封装、`F2/S1` 水位去重与时区规范、`F2/S10` 运行产物保留清理策略及 `F2/S14` 禁用新任务 `modelTarget` 最终校验 | **Wave A (Subagent A4)** | STAGE1_DONE |
| [Sprint 115](sprint-115-202612-dept-unification-and-mdm/README.md) | [F5 全平台统一部门编码](sprint-115-202612-dept-unification-and-mdm/features/F5-全平台统一部门编码/README.md) | Scope B（`v2.2.4/sprint-110/F10` S1–S4） | 全局唯一标准 `deptCode` 写入与维护权收敛、口令与 `/pki-session` 共用目录部门校验（保 D45）、`dts-platform` 统一部门解析、只读冲突盘点与按行原子迁移/回退及混合数据回归测试 | **Wave B (Subagent B1)** | STAGE1_DONE |
| [Sprint 115](sprint-115-202612-dept-unification-and-mdm/README.md) | [F6 独立主数据模块](sprint-115-202612-dept-unification-and-mdm/features/F6-独立主数据模块/README.md) | Scope B（`v2.2.4/sprint-112/F1` S1–S5，遵循纯状态拉取与不擅改正式 `imgversion.conf`） | 新建独立可运行 `source/dts-mdm/` 模块（独立库+Liquibase+`/api/internal/open-mdm/v1/*`+`change_seq`）、消费方可配置切换（`dts-dataservice`/`dts-admin`/`dts-platform` 默认向后兼容）、存量搬迁与按行回退工具、M-1～M-7 交付文档与配置补丁草案 | **Wave B (Subagent B2 + 协调方收口)** | STAGE1_DONE（正式 `imgversion.conf` 与 Compose 草案待用户确认） |

## 消化迁移与执行原则

1. **大模块之间不耦合，通过状态通信（State-Pull）**：各模块仅维护自身状态表，跨模块消费一律采用只读接口/状态拉取与变更序号，零跨库直写、零强耦合消息总线。
2. **功能先简单，满足协议要求即可**：优先复用现有架构与页面入口，零破坏性重写；严格不擅自修改正式 `imgversion.conf` 或远程部署环境。
3. **做完一个 Feature 才测试 + 最多 4 个无重叠并行子 Agent**：Wave A 四个子 Agent 严格按模块目录隔离，各自完成所属 Feature 编码与 Feature 级单测/集成测试；统筹汇总刷新交付清单哈希、统一跑 Chrome 95 全量构建后提交推送，再进入 Wave B。
