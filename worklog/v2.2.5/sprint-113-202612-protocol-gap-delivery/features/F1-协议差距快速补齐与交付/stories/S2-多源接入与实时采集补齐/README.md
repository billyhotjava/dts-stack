# S2：多源接入与实时采集补齐

- **归属**：[F1 协议差距快速补齐与交付](../../README.md)（消化迁移自原 `v2.2.4/sprint-109/F1/S2`）
- **编码波次**：**Wave 2（T01–T03 JSON/日志/Kafka 采集）+ Wave 3（T04 实时 CDC 采集）**
- **状态**：DRAFT
- **涉及协议条款**：`2.3.2.2-1`（PDF p.5，GAP-09）、`2.3.2.2-2`（PDF p.5，GAP-10）

## 场景与现状消化

- **已有基础**：关系型数据库（PG/MySQL/Oracle/SQL Server/达梦）、RESTful API（`ApiHttpSourceConnector`）、Excel/CSV 文件接入、定时/批量调度及全量/增量更新/增量追加已具备；`docker-compose-app.yml` 已内置 `dts-kafka` 4.1.2。
- **协议 4 项真实代码缺口**：
  1. 离线文件上传仅放行 `.xlsx/.xls/.csv`（`FileUploadService.java:408,1119`），缺 **JSON 文件**（`PG-006`）与 **日志文件**（`PG-007`）；
  2. 无 **消息队列（Kafka）** 数据采集连接器（`PG-005`）；
  3. **实时数据采集** 不可用（`ConnectorCapabilityService.java:83,92` CDC 默认关闭、Airbyte 为 `future` 占位，`PG-008`）。

## 本期编码 Task

| Task | 原事项 / Jira | 波次 | 协议条款 | 内容 | 状态 |
|---|---|---|---|---|---|
| [T01](T01-支持JSON与NDJSON离线文件采集.md) | `PG-006` / [S10DC-252](https://jira.yuzhicloud.com/browse/S10DC-252) | Wave 2 | `2.3.2.2-1` (p.5) | 扩展 `FileUploadService` 与接入向导支持 JSON/NDJSON 解析入受管 ODS | DRAFT |
| [T02](T02-支持日志文件离线采集与模板解析.md) | `PG-007` / [S10DC-253](https://jira.yuzhicloud.com/browse/S10DC-253) | Wave 2 | `2.3.2.2-1` (p.5) | 扩展 `FileUploadService` 支持 `.log/.txt` 模板/正则解析与错误行定位 | DRAFT |
| [T03](T03-补齐Kafka消息队列数据采集.md) | `PG-005` / [S10DC-251](https://jira.yuzhicloud.com/browse/S10DC-251) | Wave 2 | `2.3.2.2-1` (p.5) | 复用内置 `dts-kafka` 实现 `KafkaSourceConnector` 与 MQ 接入向导 | DRAFT |
| [T04](T04-提供可部署可恢复的实时数据采集.md) | `PG-008` / [S10DC-254](https://jira.yuzhicloud.com/browse/S10DC-254) | Wave 3 | `2.3.2.2-2` (p.5) | 落地可断点续传与异常恢复的实时数据采集（待确认 **D-02**） | DRAFT |

## 保留追溯项

- 已具备待验收：`PG-009` (`S10DC-255` 定时/批量)、`PG-010` (`S10DC-256` 全量/增量一致性)、`PG-029` (`S10DC-275` 多库融合)、`PG-031` (`S10DC-277` 结构/半结构/非结构化存储)。
- 外部系统联调与四库兼容：`PG-074`（归 `S12/T03`）、`PG-107～111`（归 `S12/T02`）。
