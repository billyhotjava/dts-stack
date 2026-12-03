# S2：多源接入与实时采集补齐

- **归属**：[F1 协议差距快速补齐与交付](../../README.md)（消化迁移自原 `v2.2.4/sprint-109/F1/S2`）
- **编码波次**：**Wave 2（T01–T03 JSON/日志/Kafka 采集）+ Wave 3（T04 实时 CDC 采集）**
- **状态**：`STAGE1_DONE（基线 origin/v2.2.5 @ 83ef41ca3，阶段 1 源码/本机测试/文档已完成；阶段 2–4 远程构建、部署与现场验收 PENDING）`
- **涉及协议条款**：`2.3.2.2-1`（PDF p.5，GAP-09）、`2.3.2.2-2`（PDF p.5，GAP-10）；另含 P2 范围确认项 `2.3.2.2-3`（GAP-31）、`2.3.2.3-3`（GAP-34）

## 场景与现状消化

- **已有基础**：关系型数据库（PG/MySQL/Oracle/SQL Server/达梦）、RESTful API（`ApiHttpSourceConnector`）、Excel/CSV 文件接入、定时/批量调度及全量/增量更新/增量追加已具备；`docker-compose-app.yml` 已内置 `dts-kafka` 4.1.2。
- **协议 4 项真实代码缺口**：
  1. 离线文件上传仅放行 `.xlsx/.xls/.csv`（`FileUploadService.java:408,1119`），缺 **JSON 文件**（`PG-006`）与 **日志文件**（`PG-007`）；
  2. 无 **消息队列（Kafka）** 数据采集连接器（`PG-005`）；
  3. **实时数据采集** 不可用（`ConnectorCapabilityService.java:83,92` CDC 默认关闭、Airbyte 为 `future` 占位，`PG-008`）。

## 本期编码 Task

| Task | 原事项 / Jira | 波次 | 协议条款 | 内容 | 状态 |
|---|---|---|---|---|---|
| [T01](T01-支持JSON与NDJSON离线文件采集.md) | `PG-006` / [S10DC-252](https://jira.yuzhicloud.com/browse/S10DC-252) | Wave 2 | `2.3.2.2-1` (p.5) | 扩展 `FileUploadService` 与接入向导支持 JSON/NDJSON 解析入受管 ODS | STAGE1_DONE（GAP-09 已转待正式验收） |
| [T02](T02-支持日志文件离线采集与模板解析.md) | `PG-007` / [S10DC-253](https://jira.yuzhicloud.com/browse/S10DC-253) | Wave 2 | `2.3.2.2-1` (p.5) | 扩展 `FileUploadService` 支持 `.log/.txt` 模板/正则解析与错误行定位 | STAGE1_DONE（GAP-09 已转待正式验收） |
| [T03](T03-补齐Kafka消息队列数据采集.md) | `PG-005` / [S10DC-251](https://jira.yuzhicloud.com/browse/S10DC-251) | Wave 2 | `2.3.2.2-1` (p.5) | 复用内置 `dts-kafka` 实现 `KafkaSourceConnector` 与 MQ 接入向导 | STAGE1_DONE（GAP-09 已转待正式验收） |
| [T04](T04-提供可部署可恢复的实时数据采集.md) | `PG-008` / [S10DC-254](https://jira.yuzhicloud.com/browse/S10DC-254) | Wave 3 | `2.3.2.2-2` (p.5) | 落地可断点续传与异常恢复的实时数据采集，修复同水位漏数与超批卡死（待确认 **D-02**） | IN_PROGRESS（P1 二轮复核复开 · GAP-10） |

## 保留追溯项

- 已具备待验收：`PG-009` (`S10DC-255` 定时/批量)、`PG-010` (`S10DC-256` 全量/增量一致性)、`PG-029` (`S10DC-275` 多库融合)、`PG-031` (`S10DC-277` 结构/半结构/非结构化存储)。
- 外部系统联调与四库兼容：`PG-074`（归 `S12/T03`）、`PG-107～111`（归 `S12/T02`）。

## 2026-12-02 二轮复核差距与整改方案（基线 4f6238c41）

- **GAP-09（`T01–T03`）**：JSON/NDJSON、日志模板解析与 Kafka 连接器均已完成 Stage 1 实现，转入阶段 2–4 正式验收。
- **GAP-10（`T04` P1 复开）**：`RealtimeIngestionRunner` 在 PK 模式下会永久漏掉同水位较小主键值更新或迟提交记录，在非 PK 模式下单水位超 10,000 行会永久卡在同一批次；需按极简幂等回溯与确定性分页耗尽整改（联动 GAP-31 / F4）。
- **P2 范围确认项**：
  - **GAP-31**（`PG-010` / `S10DC-256`，`2.3.2.2-3`）：`IncrementalSyncService.java:68,158,229` 禁用文件源增量且 API 源缺少有界回放能力；需明确 JDBC/API/FILE 增量能力矩阵与验收口径。
  - **GAP-34**（`PG-031` / `S10DC-277`，`2.3.2.3-3`）：`JsonParseService.java:212-251,342-356` 将嵌套 JSON 统一归类为 `STRING` 落列；需与甲方确认半结构化列类型验收口径（是否需原生 JSON/JSONB）。
