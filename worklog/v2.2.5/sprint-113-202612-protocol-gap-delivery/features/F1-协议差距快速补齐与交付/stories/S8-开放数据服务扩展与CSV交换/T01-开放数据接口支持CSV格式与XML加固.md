# T01：开放数据接口支持 CSV 格式与 XML 加固

- **唯一标识**：`V225-F1/S8/T01`（溯源原 `sprint-109/F1/S8/T04`）
- **原事项 / Jira**：`PG-049` / [S10DC-295](https://jira.yuzhicloud.com/browse/S10DC-295)
- **协议条款**：`2.3.2.7-2`（PDF p.8，GAP-19）
- **波次 / 状态**：Wave 1（低成本快赢）/ DRAFT

## 1. 极简实现方案（原则二）

1. **后端（`dts-dataservice`）**：
   - 新增轻量工具 `SimpleCsv`（RFC 4180 转义 + UTF-8 BOM）；
   - 扩展 `OpenDataResource`（`/openapi/data/v1/{code}` 与 `/batch`）按 `Accept` 或 `?format=json|xml|csv` 输出对应格式，并加固 `SimpleXml` 的 `<>&"'` 转义与 `/batch` XML 支持。
2. **前端嵌入（`ApiServicesPage.tsx`）**：试查弹窗增加参数输入框与返回格式切换（表格 / JSON / XML / CSV 预览与下载）。

## 2. Feature 级统一验证口径（原则三）

- 随 Feature 收口统一测试：JSON/XML/CSV 三格式含中文、逗号、双引号、`<>&` 特殊字符正确解析，前端构建通过。
