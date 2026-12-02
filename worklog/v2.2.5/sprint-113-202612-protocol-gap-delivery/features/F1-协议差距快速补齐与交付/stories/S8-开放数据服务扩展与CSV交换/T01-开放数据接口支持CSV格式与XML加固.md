# T01：开放数据接口支持 CSV 格式与 XML 加固

- **唯一标识**：`V225-F1/S8/T01`（溯源原 `sprint-109/F1/S8/T04`）
- **原事项 / Jira**：`PG-049` / [S10DC-295](https://jira.yuzhicloud.com/browse/S10DC-295)
- **协议条款**：`2.3.2.7-2`（PDF p.8，GAP-19）
- **波次 / 状态**：Wave 1（低成本快赢）/ `STAGE1_DONE（GAP-19 已转待正式验收；开放接口行列策略一致性联动 V225-F1/S6/T05）`

## 1. 极简实现方案（原则二）

1. **后端（`dts-dataservice`）**：
   - 新增轻量工具 `SimpleCsv`（RFC 4180 转义 + UTF-8 BOM）；
   - 扩展 `OpenDataResource`（`/openapi/data/v1/{code}` 与 `/batch`）按 `Accept` 或 `?format=json|xml|csv` 输出对应格式，并加固 `SimpleXml` 的 `<>&"'` 转义与 `/batch` XML 支持。
2. **前端嵌入（`ApiServicesPage.tsx`）**：试查弹窗增加参数输入框与返回格式切换（表格 / JSON / XML / CSV 预览与下载）。

## 2. Feature 级统一验证口径（原则三）

- 随 Feature 收口统一测试：JSON/XML/CSV 三格式含中文、逗号、双引号、`<>&` 特殊字符正确解析，前端构建通过。

## 2026-12-02 二轮复核差距与整改方案（基线 4f6238c41）

- **复核结论**：`GAP-19`（`2.3.2.7-2`）多格式交换能力在 `4f6238c41` 已通过本机测试并**已转待正式验收**（注：受控写入接口请求体采用 JSON，查询输出支持 JSON/XML/CSV 三格式）。
- **联动与验收边界**：开放接口行列策略执行一致性联动 **`V225-F1/S6/T05`**（保持状态只读零耦合）；真实第三方消费方 JSON/XML/CSV 查询与全量审计验收保留在 **阶段四 / `S12/T02`** 完成。
