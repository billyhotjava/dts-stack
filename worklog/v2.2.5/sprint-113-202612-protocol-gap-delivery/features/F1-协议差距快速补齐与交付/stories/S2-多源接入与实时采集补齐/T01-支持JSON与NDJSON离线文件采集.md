# T01：支持 JSON 与 NDJSON 离线文件采集

- **唯一标识**：`V225-F1/S2/T01`（溯源原 `sprint-109/F1/S2/T02`）
- **原事项 / Jira**：`PG-006` / [S10DC-252](https://jira.yuzhicloud.com/browse/S10DC-252)
- **协议条款**：`2.3.2.2-1`（PDF p.5，GAP-09）
- **波次 / 状态**：Wave 2 / STAGE1_DONE（GAP-09 已转待正式验收）

## 1. 协议要求与源码现状

- **源码核验**：`FileUploadService.java:408,1119` 与 `FileAccessStep.tsx:78-97,628` 仅放行 `.xlsx/.xls/.csv`。

## 2. 极简实现方案（原则二）

1. **后端（`dts-ingestion`）**：
   - `FileUploadService` 放行 `.json`、`.jsonl`（`"json"`），复用 `FileParsingLimits` 行数与大小上限；
   - 新增轻量 `JsonParseService`（直接复用内置 Jackson）：支持顶层 JSON 数组 `[{...}]` 与逐行 NDJSON；第一层键值直接映射为列，嵌套对象/数组直接序列化为 JSON 字符串落列（不做复杂 JSONPath 递归展平）；非法行返回行号与原因；
   - 完整复用现有 `ManagedFileLandingGuard`、`StagingTableService` 与受管 ODS 宽表落库管道。
2. **前端嵌入（`FileAccessStep.tsx`）**：
   - 扩展 `ALLOWED_FILE_TYPES`、`validateOfflineFile`、`accept` 支持 `.json,.jsonl`，其余字段映射与落地策略步骤 100% 复用现有向导。

## 3. Feature 级统一验证口径（原则三）

- 随 Feature 收口统一测试：JSON 数组、NDJSON、含嵌套对象与格式错误行样本解析并准确写入受管 ODS，前端构建通过。

## 2026-12-02 二轮复核差距与整改方案（基线 4f6238c41）

- **复核结论**：`GAP-09` JSON/NDJSON 离线采集 Stage 1 已在 `4f6238c41` 完成，转入阶段 2–4 正式验收。
- **P2 范围确认备注（GAP-34）**：对应 `PG-031`（`2.3.2.3-3`），`JsonParseService.java:212-251,342-356` 当前按极简方案将嵌套 JSON 对象/数组归类为 `STRING` 落列；登记为 P2 范围确认项，确认验收是否要求原生 JSON/JSONB 列类型。
