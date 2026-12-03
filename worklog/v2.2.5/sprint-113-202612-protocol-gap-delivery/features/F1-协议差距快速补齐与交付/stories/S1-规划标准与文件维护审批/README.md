# S1：规划标准与文件维护审批

- **归属**：[F1 协议差距快速补齐与交付](../../README.md)（消化迁移自原 `v2.2.4/sprint-109/F1/S1`）
- **编码波次**：**Wave 1（Day 2–5）+ Wave R2-2（原生 Excel 导入补齐）**
- **状态**：`STAGE1_DONE（基线 origin/v2.2.5 @ 83ef41ca3，阶段 1 源码/本机测试/文档已完成；阶段 2–4 远程构建、部署与现场验收 PENDING）`
- **涉及协议条款**：`2.3.2.1-2`（PDF p.5，GAP-08）、`2.3.2.4-1`（PDF p.6，GAP-35）；另含 P2 范围确认项 `2.3.2.1-1`（GAP-30）

## 场景与现状消化

- **已具备能力**（`v2.2.4` 已在 11 月补齐，本版保留验收追溯）：
  - `PG-001`（多层级数据主题规划）、`PG-002`（DOC 格式上传下载与 OLE2 文件头校验已由 `a88e90128`/`8653e6a7b` 源码补齐）、`PG-004`（制度文件分组管理）、`PG-098`（四类数据标准元模型）、`PG-121`（数仓分层规划）。
- **本期代码硬缺口（2 项）**：
  - `PG-003`（`S10DC-249`）：制度标准文件上传、替换、删除审批流及并发替换防双活闭环（`T01`，GAP-08）。
  - `PG-123`（`S10DC-369`）：二轮复核核实数据标准导入仅支持 UTF-8 CSV / ZIP，缺失原生 Excel（`.xlsx`/`.xls`）模板下载与直接导入（`T02`，GAP-35）。

## 本期编码 Task

| Task | 原事项 / Jira | 协议条款 | 内容 | 状态 |
|---|---|---|---|---|
| [T01](T01-制度标准文件维护接入审批流.md) | `PG-003` / [S10DC-249](https://jira.yuzhicloud.com/browse/S10DC-249) | `2.3.2.1-2` (p.5) | 制度标准文件上传、替换、删除接入既有审批流，补齐唯一待审替换约束与并发锁防双活 | IN_PROGRESS（P1 二轮复核复开 · GAP-08） |
| [T02](T02-支持原生Excel数据标准直接导入.md) | `PG-123` / [S10DC-369](https://jira.yuzhicloud.com/browse/S10DC-369) | `2.3.2.4-1` (p.6) | 补齐数据标准/元数据标准与标准包原生 Excel（`.xlsx`/`.xls`）直接导入及 `.xlsx` 模板下载 | Wave R2-2 / TODO（P1 二轮复核新增 · GAP-35） |

## 保留追溯的已具备待验收项（见 `assets/protocol-gap-task-matrix.csv`）

`PG-001` (`S10DC-247`)、`PG-002` (`S10DC-248`)、`PG-004` (`S10DC-250`)、`PG-098` (`S10DC-344`)、`PG-121` (`S10DC-367`)，随 `v2.2.5` 正式包在真实环境完成业务验收取证（原 `PG-123` 已于二轮复核升格为 `S1/T02` 编码项）。

## 2026-12-02 二轮复核差距与整改方案（基线 4f6238c41）

- **T01（P1 复开 · GAP-08）**：`DataStandardAttachmentService` 允许对同一 `ACTIVE` 附件重复提交多条 `PENDING_REPLACE`，顺序/并发审批会重复归档旧附件并产生两条 `ACTIVE` 附件；通过 Liquibase 部分唯一索引 + 驳回重复替换 + `FOR UPDATE` 行锁极简闭环。
- **T02（P1 新增 · GAP-35）**：`DataStandardImportService` / `MetadataStandardImportService` 仅读 CSV、`StandardPackageImportService` 与前端仅接受 `.zip`；复用同包现有 Zip-Bomb/XXE 安全工具 `ModelWorkbookIO` 与 Apache POI 新增无状态 `StandardTabularReader`，零耦合补齐 `.xlsx`/`.xls` 导入与模板下载。
- **P2 范围确认项（GAP-30，联动 `S12/T03`）**：`PG-001`（`2.3.2.1-1`）核验发现 `PlanningEditors.tsx:598-624` 与 `SubjectDomainContract.java:28-59` 缺少父主题域 / 业务对象 / 分析主题关联字段；归入 P2 范围确认并联动 **`S12/T03`** 与甲方确认验收口径后再决定是否扩字段。
