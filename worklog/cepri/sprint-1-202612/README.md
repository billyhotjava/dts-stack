# CEPRI Sprint 1 · RES 手动导入、追溯与分析

**目标**　设计工程师能在「海上风电智能化数据与模型训练平台」手动选取 RES、检查变量和异常、确认入库。数据管理员能查结果和原始行。分析人员能对比算例并按权限导出。

**建模与入库**　[数据建模工作台](https://dts.dev.yuzhicloud.com/data-modeling/dimensions/workbench)通过 RES-01 模板创建源模型，关联已有专用表或按模板新建表。离线文件接入直接选择模型，免去单独登记 RES 项目。详见[首次开放](runbook.md#首次开放)。

**手动操作边界。** 业务用户亲自选文件、发起上传、确认导入和补交失败项。平台只处理用户选定的文件。禁止启动时扫描目录、默认导入样例、后台代用户确认或通过脚本直写业务库。

[三模块需求核对与本期范围](assets/customer-scope.md) · [59 项任务总表](tasks.md) · [验收册](it/README.md) · [当前基线](it/baseline.md) · [领域画像](assets/domain-profile.md) · [非功能预算](assets/nfr-budget.md) · [迭代索引](../sprint-queue.md) · [一期方案](../phase1/第一阶段实施方案.md)

## 手动操作路径

| 用户动作 | 平台提供的能力 | 可观察结果 |
|---|---|---|
| 进入「数据集成 → 离线文件接入」，核对 RES 模板 | 提供授权选项，显示空队列 | 没有选文件就没有上传或导入任务 |
| 手动选一份或多份，点击上传解析 | 逐份鉴权、加密、校验和预览 | 可逐份查看行列、单位、时间范围、全零和错误位置。取消或关闭预览不写目标表 |
| 选算例或新建，核对版本、映射和警告，勾选后确认入库 | 对选中项再次预检、判重、逐文件执行 | 每份有独立结果。未选项不执行，重复内容不增行 |
| 从接入详情和执行历史查进度 | 展示成功、重复、待核验和失败原因，支持只补失败项 | 关页后已受理任务仍可查，超时先对账 |
| 从质量报告、资产目录或时序点核对来源 | 根据授权定位文件、修订、时间、物理行和原列 | 可核实原值，清洗副本与原件分别显示 |
| 在分析页选择算例和区间，导出所选变量 | 按有效修订提供明细、统计、分单位曲线和受控导出 | 对比 F02 与 F03，可从结果追到同一版本的源记录 |

## 范围与容量

对应[技术规范书](../req/winpower.docx) §3.1（1）及[功能复用评估](../海上风电智能化数据与模型训练平台-功能复用与差距分析.md)的 D1 离线设计数据部分，覆盖一期 P1-01～P1-05。沿用现有导航和角色。

**状态**　IN_PROGRESS，2026-12-15。6 个 Feature 均已进入开发及验证。真实业务导入、专业审定、实机验收和正式发布分别记录。见[开发验证](it/developer-checks.md)、[运行手册](runbook.md)和[交付与回退检查表](release-plan.md)。

**排期假设**　建议一个 4 周时间盒，起止日期、人员和可用人日待确认。剩余工作量约 **70.5 人日**（含 3 人日缺陷修复预留），比初版 67.5 人日增加 3 人日，来源见下表“修订说明”。按 20 个工作日折算平均约需 3.5 人全时投入。M1 约 30 人日、M2 约 40.5 人日，后半程负荷更高，需在排期时确认人员是否能在第 3 周增援。容量不足时优先保住单文件入库、回查及安全回归，批量和对比分析列为调整候选，未交付项保留原编号。

F6 的 23 人日为早期估算（现场无 K8s，2026-12-15 由 21.5 调整），单独核定设计、现场联调、离线构建和验收容量。硬件到位日期、档期和执行人员见 [F6 交付前置](features/F6-交互式开发工作台与海光计算节点管理/README.md#硬件与离线交付前置)。

| Feature | 一期工作项 | Story | Task | 人日 | 牵头 | 里程碑 | 状态 |
|---|---|---:|---:|---:|---|---|---|
| [F1 风电变量标准与算例管理](features/F1-风电变量标准与算例管理/README.md) | P1-01 | 2 | 8 | 8.5 | 数据治理 | M1 | IN_PROGRESS |
| [F2 手动上传与解析核对](features/F2-手动上传与解析核对/README.md) | P1-02、P1-03 | 2 | 9 | 11.5 | 接入开发 | M1 | IN_PROGRESS |
| [F3 确认入库与批次恢复](features/F3-确认入库与批次恢复/README.md) | P1-02、P1-03 | 3 | 13 | 22.5 | 平台开发 | S1→M1，S2/S3→M2 | IN_PROGRESS |
| [F4 质量报告与来源追溯](features/F4-质量报告与来源追溯/README.md) | P1-02、P1-04 | 2 | 6 | 8.5 | 数据治理 | M2 | IN_PROGRESS |
| [F5 算例分析与受控导出](features/F5-算例分析与受控导出/README.md) | P1-04、P1-05 | 3 | 11 | 19.5 | 数据分析 | M2 | IN_PROGRESS |
| [F6 交互式开发工作台与海光计算节点管理](features/F6-交互式开发工作台与海光计算节点管理/README.md) | 扩展（D2/T2/R2 底座） | 3 | 12 | 23 | 平台/运维 | M3 | IN_PROGRESS |

总计 **6 个 Feature、15 个 Story、59 个 Task**（其中 M1/M2 RES 主线 5 个 Feature / 47 个 Task / 70.5 人日，M3 扩展 F6 1 个 Feature / 12 个 Task / 23 人日），45 项 Task 进行中，14 项按开发或文档完成条件记为 DONE。15 个 Story 和 6 个 Feature 均为 IN_PROGRESS。人日只按子任务计一次，责任人暂按角色列出。

**修订说明（相对初版 44 项 / 67.5 人日）**

| 变化 | 人日 | 原因 |
|---|---:|---|
| 新增 F1/S1/T04 收敛字典单一来源与防漂移测试 | +0.5 | 字典有三份，同步测试会静默跳过（[ADR-01](#架构决策记录adr)） |
| 新增 F1/S1/T05 回退非目标指标模板 | +0.5 | 指标模板列为非目标（[ADR-05](#架构决策记录adr)） |
| 新增 F2/S2/T05 修正均值补偿并按预算校准上限 | +0.5 | 均值求和算法前后不一致、正负抵消时失效；单元格上限与生产体量未对齐 |
| F3/S1/T02 由 2 调为 2.5 | +0.5 | 受管目标表需按目标参数化，以便 C12 使用独立空目标（[ADR-06](#架构决策记录adr)） |
| F5/S1/T01 由 2 调为 3 | +1 | 需新建授权时序查询，绕开 `dts-analytics` 2,000 行截断（[ADR-04](#架构决策记录adr)） |

| Story | 牵头 | Task | 人日 | 关键输入 | 里程碑 | 状态 |
|---|---|---:|---:|---|---|---|
| [F1/S1 核对并发布 RES-01 变量模板](features/F1-风电变量标准与算例管理/stories/S1-核对并发布%20RES-01%20变量模板/README.md) | 数据治理 | 5 | 5 | 工作簿、78 项定义 | M1 | IN_PROGRESS |
| [F1/S2 区分工况与算例身份](features/F1-风电变量标准与算例管理/stories/S2-区分工况与算例身份/README.md) | 平台开发 | 3 | 3.5 | F1/S1 的变量口径 | M1 | IN_PROGRESS |
| [F2/S1 按项目手动选取文件](features/F2-手动上传与解析核对/stories/S1-按项目和密级手动选取文件/README.md) | 平台前端 | 4 | 5 | F1/S1 的模板契约、独立环境 | M1 | IN_PROGRESS |
| [F2/S2 识别格式并核对全文件质量](features/F2-手动上传与解析核对/stories/S2-识别格式并核对全文件质量/README.md) | 接入后端 | 5 | 6.5 | F1/S1、F2/S1 上传契约 | M1 | IN_PROGRESS |
| [F3/S1 确认单文件并写入受管目标](features/F3-确认入库与批次恢复/stories/S1-确认单文件并写入受管目标/README.md) | 接入开发 | 5 | 10 | F1/S2、F2/S2，目标库授权 | M1 | IN_PROGRESS |
| [F3/S2 避免重复并安全切换修订](features/F3-确认入库与批次恢复/stories/S2-避免重复并安全切换修订/README.md) | 平台后端 | 4 | 6 | F3/S1 的登记及写入契约 | M2 | IN_PROGRESS |
| [F3/S3 跟踪多文件批次并只恢复失败项](features/F3-确认入库与批次恢复/stories/S3-跟踪多文件批次并只恢复失败项/README.md) | 接入开发 | 4 | 6.5 | F3/S1、F3/S2 | M2 | IN_PROGRESS |
| [F4/S1 查看质量报告和有效资产](features/F4-质量报告与来源追溯/stories/S1-查看质量报告和有效资产/README.md) | 数据治理 | 3 | 4.5 | F2/S2 规则、F3/S2 修订契约 | M2 | IN_PROGRESS |
| [F4/S2 从时序点回查原始行列](features/F4-质量报告与来源追溯/stories/S2-从时序点回查原始行列/README.md) | 接入开发 | 3 | 4 | F3/S1 写入、F4/S1 来源关系 | M2 | IN_PROGRESS |
| [F5/S1 筛选有效算例并核对明细与统计](features/F5-算例分析与受控导出/stories/S1-筛选有效算例并核对明细与统计/README.md) | 数据开发 | 3 | 5.5 | F4/S1 有效视图 | M2 | IN_PROGRESS |
| [F5/S2 比较曲线并导出所选数据](features/F5-算例分析与受控导出/stories/S2-比较曲线并导出所选数据/README.md) | BI 开发 | 3 | 4.5 | F5/S1、F4/S2 | M2 | IN_PROGRESS |
| [F5/S3 联合验收从手动导入到导出](features/F5-算例分析与受控导出/stories/S3-联合验收从手动导入到导出/README.md) | 测试牵头 | 5 | 9.5 | F1～F5 的可测增量、业务账号 | M2 | IN_PROGRESS |
| [F6/S1 在管理端维护海光计算节点与硬件档案](features/F6-交互式开发工作台与海光计算节点管理/stories/S1-在管理端维护海光计算节点与硬件档案/README.md) | 管理端与平台开发 | 4 | 7 | 海光配置清单、`AdminInfraResource` | M3 | IN_PROGRESS |
| [F6/S2 部署 JupyterHub 海光多节点底座与双视图接入](features/F6-交互式开发工作台与海光计算节点管理/stories/S2-部署%20JupyterHub%20海光多节点底座与双视图接入/README.md) | 运维与平台后端 | 4 | 8.5 | 各节点 Docker 接入、BW100 DTK 镜像、全闪存储、Traefik `forward-auth` | M3 | IN_PROGRESS |
| [F6/S3 在脚本开发页集成工作台与承载节点切换](features/F6-交互式开发工作台与海光计算节点管理/stories/S3-在脚本开发页集成工作台与承载节点切换/README.md) | 平台全栈 | 4 | 7.5 | F6/S1、F6/S2、`ScriptStudioPage` | M3 | IN_PROGRESS |

## 非目标

以下内容不计入本 Sprint 验收，出现在代码中的相应改动按所列方式处理：

| 非目标 | 现状 | 处理 |
|---|---|---|
| 设计仿真指标模板 `TPL_WIND_DESIGN_SIMULATION` | 已随 `440d3854c` 进入 `master.xml:365`。其中 `LOWER_BETTER`/`HIGHER_BETTER` 等业务方向未经专业确认，并以 `case_name`（文件名）为维度，与 [ADR-02](#架构决策记录adr) 的算例身份冲突 | [F1/S1/T05](features/F1-风电变量标准与算例管理/stories/S1-核对并发布%20RES-01%20变量模板/T05-回退非目标指标模板.md) 在 M1 冻结前回退。指标设计待算例身份和有效视图完成后另行立项 |
| WeMoLab 与仿真平台直连、模型文件生成 | 未开始 | 后续 Sprint（D1 其余部分、D3） |
| 训练样本划分、特征提取、GPU 训练与部署 | 未开始 | 后续 Sprint（D2、T2、R2） |
| 试验平台与 SCADA 接入 | 未开始 | 后续 Sprint（T1、R1） |
| 菜单与角色调整 | 沿用现有导航；`991c06f37` 的菜单改名属于品牌定制，不在本 Sprint 验收范围 | 新增或移动菜单需另经用户确认 |
| M1/M2 正式构建、打包与部署 | 未安排 | 按仓库约定另行授权（G3）。M3 候选的离线交付见 Gate Registry |

## 执行顺序与里程碑门禁

4 周时间盒分为两个可演示门禁。M1 包含单份判重、未执行恢复和撤销，验证到“单文件确认入库”，回查、有效视图和修订切换整体放到 M2，确保 M1 内依赖闭合。

- **M1 门禁（第 2 周末 · 单文件入库）**：覆盖 `F1 + F2 + F3/S1`。先由 [F2/S1/T01](features/F2-手动上传与解析核对/stories/S1-按项目和密级手动选取文件/T01-核对业务账号与隔离范围.md) 确认项目独占目标表，完成授权账号可写和受限账号拒写验证，再由业务用户在该目标手动完成 F01 的预览、取消、再确认入库。执行历史显示执行编号，目标表新增 6,001 行且带修订号与物理行号。验证 C01、C03、C04、C05。未过 M1 不进入批量验收。
- **M2 门禁（第 4 周末 · 修订、追溯、对比与全量回归）**：覆盖 `F3/S2～S3 + F4 + F5`。完成修订切换、有效视图、原值回查、双算例对比、25 份批次恢复与全量验收。验证 C02、C06～C12。
- **M3 候选门禁（海光计算节点与交互式工作台）**：覆盖 `F6/S1～S3`，独立于 M1/M2 排期。F6 已进入本机开发验证。排期前确认接入与调度方案、离线交付输入和验证容量。交付时验证海光节点档案与卡位、JupyterHub 双视图、CPU 到 BW100 切换与归档。对应 C13～C15。

依赖核对：M1 内各任务的前置（F1/S1、F1/S2、F2/S1/T04、F2/S2/T01）均在 M1 内；M2 中 F4/S2/T02 依赖的 F4/S1/T02、F4/S2/T03 依赖的 F3/S2/T02 均在 M2 内，且按下列周次排在其前。

1. **第 1 周，钉住契约。** 数据治理完成 F1/S1/T01、T04 并确认 F1/S2/T01 的身份契约；架构完成 F3/S1/T01 写入与状态契约；测试完成 F2/S1/T01 账号与隔离目标核对。同时完成 F1/S1/T05 指标模板回退，评审 [ADR-04](#架构决策记录adr) 的时序查询方案。未取得业务账号前走合成数据组件测试。
2. **第 2 周，冲刺 M1。** F2/S2（含 T05）→ F3/S1/T02 → T03 → T04 → T05。开发先用隔离合成文件贯通，再由用户手动选 F01 验收，用数据库集成验证核实 6,001 行和首末值，页面原值回查留到 M2。
3. **第 3 周，修订与追溯。** F3/S2（判重、修订切换）→ F4/S1/T02 有效视图 → F4/S2 原值回查；F3/S3 批次与恢复并行；F5/S1/T01 时序查询接口按 ADR-04 开发。用户手动选 F02、F03 核对同编号并存。
4. **第 4 周，冲刺 M2。** F5/S1～S2 分析与导出，F5/S3 汇总旧格式回归、权限、故障、性能、缺陷复测和验收材料。用户在另一授权空目标（[ADR-06](#架构决策记录adr)）手动选 25 份。无需清空现存业务数据。

真实数据未由用户提交时，相关用例留待验收，禁止为填满报告代为导入。

## 架构决策记录（ADR）

“拟定”表示本次评审提出、待 G1 评审会确认；确认后实施期不再重议。

| 编号 | 决策点 | 选择 | 理由 | 影响 | 状态 |
|---|---|---|---|---|---|
| ADR-01 | 变量字典的权威来源 | 以标准包内结构化映射为权威，CSV 数据元及 TSV 从同一映射发布。接入侧 `res-01.tsv` 与平台侧 `res-01-dictionary.tsv` 视为派生文件，必须包含显式 `status` 列，由同一构建中的契约测试逐项比对 code、unit、field、status，测试找不到文件时失败而不是跳过 | 标准包走既有发布、版本和审计流程；三份文件现在各自维护，`status` 口径不同（账本 L14） | F1/S1/T02、T04；`ResFileParser` 字典加载改读显式 `status` | 拟定 |
| ADR-02 | 算例与修订身份 | 算例在授权范围内唯一，键为 `(scope_key, case_key)`。`case_key` 默认取文件名去掉 `.res`，用户可在确认前修改。每次入库生成新的 `revision_id`（UUID）；同一 `scope_key` 内非失败且未撤销的修订按 `file_sha256` 唯一。文件名六段原文保存，推断的业务含义不自动生效（见[领域画像](assets/domain-profile.md#文件名分段)） | F02、F03 编号相同但风速不同，必须是两个算例；工作簿序号不能作主键 | F1/S2、F3/S1/T02、F3/S2 | 拟定 |
| ADR-03 | 写入事务边界 | 一份文件一个修订、一个数据库事务，只追加。RES 写入路径禁止 `truncateFirst`、`deleteBeforeInsertEquals` 和隐式扩列，目标表必须预建且结构与模板一致，否则拒绝 | 现有 `ManagedOdsTableWriter.writeRows` 支持清表、先删后写和 `ALTER TABLE`（账本 L09），这些行为会破坏旧修订 | F3/S1/T04 需新增严格模式或 RES 专用入口 | 拟定 |
| ADR-04 | 时序查询与 2,000 行截断 | 不经过 `dts-analytics` 的 MBQL 查询。新建授权时序查询接口，统计（点数、最值、均值、零值数）在服务端按全部有效点计算；明细分页返回；曲线显示用服务端保极值分桶降采样，响应中同时给出原始点数与显示点数 | `MbqlToSqlService.java:96` 默认上限 2,000 行，单算例 6,001 点会被静默截断；放开全局上限会影响其他报表 | F5/S1/T01、F5/S2/T01；F5 页面落点由 F5/S2/T01 在 G1 评审定 | 拟定 |
| ADR-05 | 指标模板 `TPL_WIND_DESIGN_SIMULATION` | 列为本 Sprint 非目标。不修改已执行的 changeSet，新增一个回退 changeSet 删除该内置模板，并从此不再随版本下发 | 业务方向未经确认；以文件名为维度与 ADR-02 冲突；已执行的 changeSet 不能直接删改 | F1/S1/T05 | 已定（2026-12-15 用户确认） |
| ADR-06 | 验收目标隔离 | 受管目标表名作为任务参数，默认 `ods_wind_res_series`。C12 使用同一隔离数据源中的另一张同结构表（如 `ods_wind_res_series_accept`），不清表、不新建数据库 | 验收步骤假设用户已在默认表中手动导入前三份，C12 要从空目标开始计数 | F3/S1/T02、F5/S3/T05 | 拟定 |
| ADR-07 | M1/M2 划分 | M1 只到单文件入库；F4 全部和 F3/S2～S3 归入 M2 | 原划分中 M1 的 F4/S2 依赖 M2 的 F4/S1/T02、F3/S2/T02，无法闭合 | 执行顺序与里程碑 | 已定（2026-12-15 用户确认） |
| ADR-08 | 计算节点管理落位（Admin vs Platform） | 节点档案、规格、卡位分配、会话与 Hub 接入参数存于 `dts-platform`；`dts-admin` 提供 `SYSADMIN` 专属界面（新增 `/admin/compute-nodes`，含接入设置页签），经新增的平台内部接口读写，在 admin 侧脱敏与审计；业务选点、空闲卡只读展示与会话切换在 `dts-platform`（`ScriptStudioPage` 新增页签） | 现场无 K8s 调度器，卡位、维护闸门与会话须在平台同一事务中仲裁。这与数据湖“admin 持有、推送平台”的分工相反，属有意偏离。Hub 参数不走 `/api/admin/infra/settings/{service}`，因其转发 `dts-ingestion` 且服务名白名单固定（账本 L28） | F6/S1、F6/S3；扩展平台 dts-admin 服务白名单（账本 L29）；`menus.ts` 新增 `SYSADMIN` 菜单项需在实施前确认 | 拟定（2026-12-15） |
| ADR-09 | 海光 BW100 交互式工作台底座与调度 | JupyterHub、JupyterLab 4 与 Notebook 7。现场没有 K8s，不引入 K3s/Swarm：各承载节点只装 Docker Engine（远程 API 内网 mTLS）、驱动/DTK、全闪客户端与 `dcu-exporter`；Hub 随 Compose 部署在管控主机，自定义 `DtsNodeDockerSpawner` 按平台下发的节点连接；卡位由平台分配表唯一仲裁，容器只透传所分配卡的设备节点，Spawner 启动前回调平台核验。CPU 规格默认运行在训练节点。全闪挂载提供已保存文件漫游。浏览器接入和切换契约见 [F6 总览](features/F6-交互式开发工作台与海光计算节点管理/README.md) | 2026-12-15 确认现场无 K8s 环境，原 K3s + 设备插件方案作废；海光训练节点为 x86_64 | F6/S2、F6/S3；S2/T02 由 2.5 调为 3.5、S3/T01 由 2 调为 2.5；镜像架构与交付矩阵由 F6/S2/T01 确认 | 拟定（2026-12-15，无 K8s 已确认） |
| ADR-10 | 交互式工作台初期安全与密级边界 | 工作台可连接指定库与共享数据目录，暂缓该数据访问的密级与细粒度数据权限。按 DTS 身份隔离目录，连接经环境变量/`dts_env` 注入，节点与镜像配额集中管控。工作台准入、会话归属、规格白名单及同源信任边界由 F6/S2/T03 和 F6/S3/T01 评审 | 区分数据访问范围与工作台控制面授权 | F6/S2、F6/S3；后续密级收口另立任务 | 数据范围已定（2026-12-15 用户确认），接入设计拟定 |

## 端到端契约链（Vertical Slice）

**写入链（M1）**

| 层 | 落点 | 签名要点 | 现状 |
|---|---|---|---|
| UI 入口 | 数据集成 → 离线文件接入：`FileAccessStep`（`validateOfflineFile(file, allowRes)`）→ `ResFilePreview`（均见 L22）→ 确认入库按钮 | 用户选文件、看预览、选算例、勾选后点“确认入库” | 新建向导提供独立 RES 解析队列，保留常规文件流程。RES 专用入口按服务端能力开放单文件确认（L10） |
| 上传 API | `POST /api/ingestion/files/upload-and-parse`（平台 L01 → 接入 L02） | multipart 使用 `file`、`classification?`、`previewLimit?`，未传密级时使用 `INTERNAL`；响应保留 `fileId/fileHash/fileType/columns/rowCount/preview`，RES 增加 `resProfile`（L03、L21） | 已实现，待联调 |
| 解析 Service | `FileUploadService` RES 分支（L04）→ `ResFileParser.parse`（L05） | 输出 `Profile{templateVersion, dictionaryVersion, firstDataLine, rowCount, startTime, endTime, firstStep, stepMismatchCount, firstMismatchLine, channels[], notProvided[]}` | 已实现；版本号写死（L05），由 F1/S1/T02 改为读取发布版本 |
| 算例 API | `GET /api/ingestion/wind/cases?targetDataSourceId=…` 与 `POST /api/modeling/res-models` | 见 [F1/S2/T01](features/F1-风电变量标准与算例管理/stories/S2-区分工况与算例身份/T01-定义算例与修订契约.md) | 已开发，待联验 |
| 确认 API | 复用 `POST /api/ingestion/tasks`（L16）保存任务，通过 `POST /api/ingestion/tasks/{id}/admit` 准入后，`POST /api/ingestion/tasks/{id}/execute/async`（L17）执行 | `sourceConfig` 增加 `_fileType=res`、`_resCase{modelId, planId, projectId, caseId, revisionId, templateVersion, dictionaryVersion, batchId}`；服务端重查授权、摘要、覆盖区间与目标 | 单文件已接入，待业务联调，见 [F3/S1/T01](features/F3-确认入库与批次恢复/stories/S1-确认单文件并写入受管目标/T01-评审写入与状态契约.md) |
| 执行 Service | 平台 `isDirectStructuredFileTask`（L18）→ `IngestionTaskService` 读取 `_fileId`/`_fileLanding`（L11）→ `ResLandingService.execute` → `ResSeriesWriter.append` → 执行成功后确认来源（L12） | 增加 `rowNumberKind=RES_PHYSICAL_LINE`；严格追加模式（ADR-03） | 隔离库已验证 |
| 数据 | 目标数据源：`ods_wind_res_series`（或 ADR-06 的验收表）；接入库：`wind_res_case`、`wind_res_case_revision` | 见 [F3/S1/T02](features/F3-确认入库与批次恢复/stories/S1-确认单文件并写入受管目标/T02-预建受管表与修订登记.md)：`uk(revision_id, time_s)`、`uk(revision_id, source_line)`、`uk(scope_key, file_sha256)` | 开发库已建，业务验收待执行 |
| 迁移 | 接入库 Liquibase：`dts-ingestion/.../changelog/20261216_01_wind_res_case_revision.xml`（L20）；目标表由预建脚本创建，不走隐式扩列 | 建两张登记表及唯一约束；目标表 DDL 与模板版本绑定 | 开发库已建，业务验收待执行 |

**读取链（M2）**

| 层 | 落点 | 签名要点 | 现状 |
|---|---|---|---|
| 原值回查 | `POST /api/ingestion/files/source-rows/lookup`（L19）→ `FileSourceRowService` RES 分支（L06）→ `ResFileParser.readSourceRow`（L07） | 请求 `fileId + fileChecksum + rowNumber`；响应 `rowNumberKind=RES_PHYSICAL_LINE` 与原始字符串 | 已实现；修订映射与授权联调待 F4/S2 |
| 时序查询 | 新建授权时序查询接口（ADR-04） | 见 [F5/S1/T01](features/F5-算例分析与受控导出/stories/S1-筛选有效算例并核对明细与统计/T01-建立授权查询和聚合契约.md) | 待建 |
| 有效视图 | 接入库先解析授权有效修订，再按修订白名单查询目标库。禁止假设两库能直接关联 | 由 F4/S1/T02 定义 | 待建 |

## 现状勘察账本（Context Ledger）

以下保留立项时的代码位置与问题。开发后的落点、已处理缺陷与剩余项见[验证记录](it/developer-checks.md)。

一次勘察的事实，路径相对仓库 `source/`，基于 `d4023f083`。下游任务引用编号 `L01`～`L24`，不重复扫描；新发现只追加。

| # | 事实 | 证据（文件:行） |
|---|---|---|
| L01 | 平台上传代理 `POST /api/ingestion/files/upload-and-parse`，旧上传接口已返回 410 | `dts-platform/.../web/rest/IngestionTaskProxyResource.java:1422`、`:1409` |
| L02 | 接入服务上传入口 | `dts-ingestion/.../web/rest/FileUploadResource.java:86` |
| L03 | 上传响应 DTO 含 `resProfile`（`@JsonInclude NON_NULL`） | `dts-ingestion/.../service/etl/FileUploadService.java:100`、`:227` |
| L04 | 上传解析按 `fileType=res` 分流到 `ResFileParser.parse` | `FileUploadService.java:1012` |
| L05 | `ResFileParser.parse` 入口；模板与字典版本写死为 `"RES-01"`、`"RES-01-v1"`；字典加载要求 189 个物理列、201 项 | `ResFileParser.java:89`、`:149`、`:61` |
| L06 | 原值回查对 `.res.enc` 走 RES 分支，返回 `RES_PHYSICAL_LINE` | `dts-ingestion/.../service/etl/FileSourceRowService.java:58`、`:62` |
| L07 | `readSourceRow` 只解析表头再顺序读到目标行，拒绝表头行号 | `ResFileParser.java:157` |
| L08 | 解析上限：`MAX_ROWS=100,000`、`MAX_CELLS=2,000,000`、`MAX_TEXT_CHARS=32,000,000` | `FileParsingLimits.java:25`、`:27`、`:29` |
| L09 | 受管写入 `writeRows(targetDataSourceId, rawTargetTable, columns, rows, truncateFirst, deleteBeforeInsertEquals, conflictColumns, conflictMode)` 在单连接事务内执行，支持 `TRUNCATE`、按条件 `DELETE` 和 `ALTER TABLE` 扩列 | `ManagedOdsTableWriter.java:124`、`:155`、`:285`、`:347` |
| L10 | 常规向导拦截 RES。设计仿真专用入口要求服务端声明 `resProfile.landingMode=RES_APPEND`、覆盖范围一致并逐份勾选 | `accessManagedFile.ts`、`ResLandingPanel.tsx` |
| L11 | 执行时要求 `_fileId`，读取 `_fileLanding` | `dts-ingestion/.../service/IngestionTaskService.java:1285`、`:1308`、`:1541` |
| L12 | RES 执行初始固定文件身份，核验完成才登记 `RES_PHYSICAL_LINE`。CSV、Excel 仍用既有位置契约 | `FileExecutionSourceService.freeze`、`IngestionTaskService.finalizeDirectFileExecutionSuccess` |
| L13 | 标准包 `wind-res-01-standards` 已登记 | `dts-platform/src/main/resources/standard-packages/manifest.json:107` |
| L14 | 接入侧 `status` 由说明是否等于“待释义”推断；平台侧 `res-01-dictionary.tsv` 有显式 `status` 列 | `ResFileParser.java:52`；`dts-platform/src/main/resources/wind/res-01-dictionary.tsv:1` |
| L15 | 字典同步测试仅在 `../dts-ingestion/.../res-01.tsv` 存在时执行，否则静默通过 | `dts-platform/src/test/.../StandardPackageBuiltinServiceTest.java:147`、`:184` |
| L16 | 任务保存与批量保存 | `IngestionTaskProxyResource.java:140`、`:287` |
| L17 | 任务执行、异步执行、重试、执行历史、取消 | `IngestionTaskProxyResource.java:821`、`:867`、`:917`、`:978`、`:1055` |
| L18 | 平台判断“结构化文件直写任务” | `IngestionTaskProxyResource.java:3070` |
| L19 | 原值回查代理路由 | `dts-platform/.../web/rest/FileSourceRowProxyResource.java:25`；前端 `src/api/fileSourceRows.ts:34` |
| L20 | 接入库 Liquibase 已增加 `20261216_01_wind_res_case_revision.xml`；`IngestionTask` 只有 `ownerDept`、`stagingTableName`，没有项目字段 | `dts-ingestion/src/main/resources/config/liquibase/changelog/`；`IngestionTask.java:122`、`:130` |
| L21 | 前端 `ResProfile`/`ResVariableStatus` 类型 | `dts-platform-webapp/src/api/ingestion.ts:376`、`:396`、`:411` |
| L22 | 前端文件校验 `validateOfflineFile(file, allowRes)`；文件类型识别 `.res → "res"`；预览组件 | `FileAccessStep.tsx:99`；`shared/ingestionFormHelpers.ts:454`；`ResFilePreview.tsx:12` |
| L23 | `dts-analytics` MBQL 默认 `limit = 2000` | `dts-analytics/.../service/MbqlToSqlService.java:96` |
| L24 | 非目标指标模板的 Liquibase include | `dts-platform/src/main/resources/config/liquibase/master.xml:365` |
| L25 | 脚本开发页与后端服务：当前支持 SQL 只读及 Airflow `dts_script_sandbox` 300s 无网沙箱，Spark 暂返回 `ENGINE_UNAVAILABLE` | `dts-platform-webapp/src/pages/explore/etl/ScriptStudioPage.tsx`、`dts-platform/.../service/development/ScriptStudioService.java`、`AirflowScriptExecutionRunner.java` |
| L26 | 管理端基础设施菜单与接口：`SYSADMIN` 独享 `data-lake`、`infra-settings`、`ops`，凭据经 `AdminInfraResource` 脱敏与审计 | `dts-admin-webapp/src/admin/config/menus.ts:11`、`views/infra-settings.tsx:11`、`dts-admin/.../web/rest/AdminInfraResource.java:43` |
| L27 | Traefik 同源 `platform-forward-auth` 注入 `X-DTS-User` 等头且 `frameDeny: false`，支持同域 iframe 与下游免登 | `services/dts-proxy/dynamic/traefik-dynamic.yml:18`、`dts-platform/.../web/rest/ForwardAuthResource.java:95` |
| L28 | 管理端“集成设置”后端转发 `dts-ingestion`，服务名白名单固定为 `platform\|addax\|airflow\|openmetadata\|dbt` | `dts-admin/.../service/infra/IngestionInfraClient.java`、`dts-ingestion/.../security/InternalServiceRequestPolicy.java:59`、`dts-ingestion/.../web/rest/InfraSettingsResource.java:36` |
| L29 | 平台只放行 dts-admin 调用 6 个固定内部路径；数据湖由 admin 持有并经 `PlatformInfraClient` 推送平台 | `dts-platform/.../security/ServiceDependencyAuthenticationFilter.java:174`、`dts-admin/.../service/infra/InfraAdminService.java:70` |
| L30 | 脚本类型白名单只有 `SQL/PYTHON/SHELL/SPARK`，新增 `NOTEBOOK` 需改此处 | `dts-platform/.../service/development/ScriptStudioService.java:610` |

**G1 必须确定的边界**　已确认每个项目独占一张专用表。每个业务项目使用独立的 RES 源模型，一个建模方案可包含多个模型。访问沿用 DTS 的建模、数据源、表资产和任务权限。关联模型和入库需要表资产导入权限，导出另需导出权限。共享目标须增加稳定的业务项目标识并纳入判重、查询和导出条件。F3 的确认需保存预览时的当前修订或锁版本，切换时条件更新。

**开放问题**（勘察未决，由对应任务确认）

| 问题 | 影响 | 负责任务 |
|---|---|---|
| DTS 接入任务没有“项目”字段（L20）。仅一项目独占一表时可采用物理授权范围，共享表需独立的业务项目标识，`ownerDept` 只作展示 | 判重范围、算例可见范围 | F1/S2/T01 |
| 文件名六段含义。样例显示第 4 段与实测平均风速一致，推断见[领域画像](assets/domain-profile.md#文件名分段) | 工况筛选能否正式启用 | F1/S1/T01（专业确认） |
| 生产文件最大时长与采样率。现有上限约 10,582 行 | 是否调整 L08 上限 | F2/S2/T05、[非功能预算](assets/nfr-budget.md) |
| 123 项待释义变量、坐标系、全零通道是否启用 | 专业指标与阈值 | F1/S1/T01 |
| M1 项目与目标表的独占对应、授权账号写入、受限账号拒写，以及 M2 的 C12 验收表 | 缺少独占或正反权限证据时，C05 真实样例待验。C12 仍需单独核对空目标 | F2/S1/T01 |
| ~~cepri 与 v2.2.5 开发栈容器名互斥~~ 已定：v2.2.5 本机容器已由用户删除，分时使用（2026-12-15） | 本机只运行 cepri 栈；v2.2.5 数据保留 | 见[基线](it/baseline.md#环境互斥) |

## Definition of Ready

任务从 DRAFT 改为 READY 前须同时满足：

- [ ] 目标是可测试的结果；
- [ ] 涉及的路由、DTO、表、事件写明字段名和类型（可引用本账本与契约链）；
- [ ] UI 触发 → API → Service → 数据路径无“待定”层；
- [ ] 用户可见的任务写明页面、控件和点击步骤；
- [ ] 前置任务的契约已存在；
- [ ] 每条完成条件对应一个测试或一个走查步骤。

F1/S2/T01、F3/S1/T01、F3/S1/T02、F5/S1/T01 的拟定契约待 G1 评审。各任务按实际开发进展和前置条件维护状态。F6 的准入、调度与离线交付待决项由对应任务收敛，见 [F6 总览](features/F6-交互式开发工作台与海光计算节点管理/README.md)。

## 共同约定

- **入口与操作**　沿用现有菜单和原向导。文件队列放在来源步骤，预览、算例与版本放在确认区域，详情页展示批次结果。空态明确无数据，处理中可见进度，失败有位置和原因，无权不展示旧值，成功显示执行号。覆盖 Chrome 95 和当前浏览器。
- **上传边界**　每次一个 `file`、默认内部的可选 `classification` 和可选 `previewLimit`。加密暂存和字段密级封存仅供预览与后续引用。取消后废弃待提交引用，暂存文件按既有保留策略处置。
- **确认边界**　接入任务只引用已封存文件和 `_fileLanding`，服务端重查授权、摘要与目标，不信任浏览器传入的路径、列名或行数。
- **状态与事务**　预览 → 待确认 → 已受理 → 执行中 → 待核验 → 生效，另记录重复、失败、已撤销等结果。状态转移表见 F3/S1/T01。事务边界见 ADR-03。
- **字典**　见 ADR-01。
- **读取**　普通查询仅访问获授权的当前有效修订，统计与导出不得受显示降采样影响（ADR-04）。原值回查服务端复核访问权限和摘要。导出重新授权并审计。原始记录、解密内容、账号口令均不放入 Sprint 文档。
- **工程完成条件**　设计项形成可评审契约。开发项包含相应单测或组件验证、异常路径和评审。迁移项在干净库上执行并验证约束、兼容及恢复。测试项记录结果和缺陷，发现问题后回到原任务修复并复验。分别记录代码、正式交付包、部署和真实业务操作。

## 需求追溯

| 一期工作项与规则 | 实施任务 | 用例 | 端到端结果 |
|---|---|---|---|
| P1-01 §1.1、§3.2 Q02 | [F1/S1 / T01～T05](features/F1-风电变量标准与算例管理/stories/S1-核对并发布%20RES-01%20变量模板/README.md) | [C01](it/README.md#c01) | 未执行 |
| P1-01 §1.2、§3.3 | [F1/S2 / T01～T03](features/F1-风电变量标准与算例管理/stories/S2-区分工况与算例身份/README.md) | [C02](it/README.md#c02) | 项目隔离和算例选择已分层验证，待联验 |
| P1-02、P1-03 §2、§3.1 第 1 项 | [F2/S1 / T01～T04](features/F2-手动上传与解析核对/stories/S1-按项目和密级手动选取文件/README.md) | [C03](it/README.md#c03) | 未执行 |
| P1-02、P1-03 §3.1～3.2 Q01～Q06 | [F2/S2 / T01～T05](features/F2-手动上传与解析核对/stories/S2-识别格式并核对全文件质量/README.md) | [C04](it/README.md#c04) | 未执行 |
| P1-02、P1-03 §3.1 第 3～4 项、§3.3 | [F3/S1 / T01～T05](features/F3-确认入库与批次恢复/stories/S1-确认单文件并写入受管目标/README.md) | [C05](it/README.md#c05) | 未执行 |
| P1-02、P1-03 §1.2、§3.3 一致性规则 | [F3/S2 / T01～T04](features/F3-确认入库与批次恢复/stories/S2-避免重复并安全切换修订/README.md) | [C06](it/README.md#c06) | 修订切换及失败恢复已分层验证，待联验 |
| P1-02、P1-03 §3.1 第 5 项、§3.3 | [F3/S3 / T01～T04](features/F3-确认入库与批次恢复/stories/S3-跟踪多文件批次并只恢复失败项/README.md) | [C07](it/README.md#c07) | 合成数据分层验证，端到端待验 |
| P1-02、P1-04 §3.2 Q01～Q06、§3.3 | [F4/S1 / T01～T03](features/F4-质量报告与来源追溯/stories/S1-查看质量报告和有效资产/README.md) | [C08](it/README.md#c08) | 未执行 |
| P1-02、P1-04 §3.3 直写约束、§5.2 A01、A09 | [F4/S2 / T01～T03](features/F4-质量报告与来源追溯/stories/S2-从时序点回查原始行列/README.md) | [C09](it/README.md#c09) | 未执行 |
| P1-04、P1-05 §4 算例总览、明细与统计 | [F5/S1 / T01～T03](features/F5-算例分析与受控导出/stories/S1-筛选有效算例并核对明细与统计/README.md) | [C10](it/README.md#c10) | 未执行 |
| P1-04、P1-05 §4 时序、散点及受控导出 | [F5/S2 / T01～T03](features/F5-算例分析与受控导出/stories/S2-比较曲线并导出所选数据/README.md) | [C11](it/README.md#c11) | 未执行 |
| P1-04、P1-05 §5.2 A01～A10、§5.3 | [F5/S3 / T01～T05](features/F5-算例分析与受控导出/stories/S3-联合验收从手动导入到导出/README.md) | [C12](it/README.md#c12) | 未执行 |
| 扩展 · 算力节点与硬件管理（ADR-08） | [F6/S1 / T01～T04](features/F6-交互式开发工作台与海光计算节点管理/stories/S1-在管理端维护海光计算节点与硬件档案/README.md) | [C13](it/README.md#c13) | 未执行 |
| 扩展 · 海光 BW100 JupyterHub 底座（ADR-09/10） | [F6/S2 / T01～T04](features/F6-交互式开发工作台与海光计算节点管理/stories/S2-部署%20JupyterHub%20海光多节点底座与双视图接入/README.md) | [C14](it/README.md#c14) | 未执行 |
| 扩展 · 脚本开发页工作台与切节点（ADR-08/09） | [F6/S3 / T01～T04](features/F6-交互式开发工作台与海光计算节点管理/stories/S3-在脚本开发页集成工作台与承载节点切换/README.md) | [C15](it/README.md#c15) | 未执行 |

## Gate Registry

| Gate | 项目 | 状态 | 证据 | 未过则关联 Task |
|---|---|---|---|---|
| G0 | M1/M2 交付基线 | GAP | [`it/baseline.md`](it/baseline.md)记录了基线入口和分时使用。[C05](it/README.md#c05)记录了本地空表预建，项目独占映射和业务账号正反写入未实证 | F2/S1/T01，影响 C05。C12 空目标单独核对 |
| G0 | 领域与数据画像 | PASS | [`assets/domain-profile.md`](assets/domain-profile.md)：25 份样例全量画像、术语与文件名分段推断（推断待专业确认，不影响 PASS） | - |
| G0 | 领域不变量自检 | PASS | 见 [ADR](#架构决策记录adr)：沿用现有菜单与角色、用户手动导入、默认内部、不清表不扩列 | - |
| G1 | 契约链贯通 | GAP | 见[端到端契约链](#端到端契约链vertical-slice)：各层已有落点，算例、确认、写入、时序查询契约为拟定稿 | F1/S2/T01、F3/S1/T01、F3/S1/T02、F5/S1/T01 |
| G1 | 非功能预算 | GAP | [`assets/nfr-budget.md`](assets/nfr-budget.md)：解析上限与查询截断已量化，生产体量与性能目标待来源方和测试实测 | F2/S2/T05、F5/S3/T02 |
| G2 | 实现与集成 | GAP | 已在隔离 PostgreSQL 和组件中验证质量、回查、时序、导出与批次恢复，真实业务角色、密级及审批仍待联调 | F2/S2/T04、F3/S1/T04、F5/S3/T01 |
| G3 | M1/M2 发布安全 | PENDING | 正式构建与发布未排期。F5/S3/T04 已提供[交付检查表](release-plan.md)，正式包和部署证据待补 | F5/S3/T04 |
| G4 | 可运维性 | PENDING | [运行手册](runbook.md)已编写，待现场恢复演练 | F3/S3/T04、F5/S3/T04 |
| G4 | DoD 验收 | PENDING | [`it/README.md`](it/README.md)：C01～C12 均未执行 | F5/S3/T05 |
| G0 | M3 硬件与离线输入 | GAP | [F6 交付前置](features/F6-交互式开发工作台与海光计算节点管理/README.md#硬件与离线交付前置)已列供货输入、到位条件和分工，日期与具名负责人待确认 | F6/S1/T01、F6/S2/T01～T02 |
| G1 | M3 准入与调度设计 | GAP | [F6 总览](features/F6-交互式开发工作台与海光计算节点管理/README.md)记录角色准入、会话归属、规格校验、CPU 节点接入和切换失败语义的拟定方案 | F6/S1/T01、F6/S2/T02～T03、F6/S3/T01 |
| G2 | M3 开发与集成 | GAP | 节点、Hub 和工作台已完成本机专项验证，待真实节点、存储与双视图联调 | F6/S1/T04、F6/S2/T04、F6/S3/T04 |
| G3 | M3 离线交付与部署 | PENDING | Hub、CPU、DCU 镜像的正式构建环境、目标架构和回退方案待确认。产物须按 `imgversion.conf` 核对，并归档源码 SHA、镜像 ID/digest、离线包校验和与部署结果 | F6/S2/T01、F6/S2/T03 |
| G4 | M3 联合验收和运维交接 | PENDING | C13～C15 待执行。登记值班责任、会话回收和节点维护操作，分别留存构建、部署与业务验收证据 | F6/S1/T04、F6/S2/T04、F6/S3/T04 |

**迭代复盘**　时间盒结束时按任务编号记录实际交付、未完成原因、剩余估算与责任人，列明差异及缺陷复测结果。业务验收缺证据时保留待验状态。
