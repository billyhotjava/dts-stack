# T03：补齐 Kafka 消息队列数据采集

- **唯一标识**：`V225-F1/S2/T03`（溯源原 `sprint-109/F1/S2/T01`）
- **原事项 / Jira**：`PG-005` / [S10DC-251](https://jira.yuzhicloud.com/browse/S10DC-251)
- **协议条款**：`2.3.2.2-1`（PDF p.5，GAP-09）
- **波次 / 状态**：Wave 2 / STAGE1_DONE（GAP-09 已转待正式验收）

## 1. 协议要求与源码现状

- **源码核验**：`docker-compose-app.yml:1163-1214` 已内置 `dts-kafka` 4.1.2；`SourceConnector` SPI 仅有 `ApiHttpSourceConnector`；前端 `AccessKind` 仅为 `"database" | "api" | "file"`。

## 2. 极简解耦实现方案（原则一 + 原则二）

1. **最小表设计（`dts-ingestion` Liquibase `changelog/20261202_01_mq_ingestion_checkpoint.xml`）**：
   - 仅建 1 张位点状态表 `ingestion_mq_checkpoint`（`id, task_id, topic, partition_id, committed_offset, last_error_summary, updated_at`，唯一键 `(task_id, topic, partition_id)`），**不另建复杂死信管理表**（解析失败计数与最近错误摘要记入运行日志）。
2. **`KafkaSourceConnector`（注册至 `SourceConnectorRegistry`）**：
   - 配置项精简：Bootstrap Servers、Topic、Consumer Group、起始位置（`earliest/latest`）、消息格式（`JSON/RAW_TEXT`）、单批上限；
   - 支持测试连接、拉取预览前 10 条消息推断列、按批消费写入受管 ODS 宽表（附 `_mq_topic, _mq_partition, _mq_offset`）并持久化位点；执行状态仅更新本模块任务运行表。
3. **前端嵌入（`dts-platform-webapp`）**：
   - `ConnectionProfileFormModal.tsx` 增加 Kafka 连接类型；`AccessWorkspace.tsx` + `AccessPlanWizardPage.tsx` 新增 `MqAccessStep.tsx`（选连接、填 Topic/消费组、预览字段），复用既有第 3 步落地策略。

## 3. Feature 级统一验证口径（原则三）

- 随 Feature 收口统一测试：连接测试、消息预览、批量落库与位点断点续传验证，前端构建通过。

## 2026-12-02 二轮复核差距与整改方案（基线 4f6238c41）

- **复核结论**：`GAP-09` Kafka 消息队列采集连接器 Stage 1 已在 `4f6238c41` 完成，无新增代码缺口，转入阶段 2–4 正式构建部署与真实环境联调验收。
