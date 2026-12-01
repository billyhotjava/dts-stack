# T01：报表工厂与分析支持 Word（.docx）导出

- **唯一标识**：`V225-F1/S9/T01`（溯源原 `sprint-109/F1/S9/T08`）
- **原事项 / Jira**：`PG-057` / [S10DC-303](https://jira.yuzhicloud.com/browse/S10DC-303)
- **协议条款**：`2.3.2.8-6`（PDF p.9，GAP-21）
- **波次 / 状态**：Wave 1（低成本快赢）/ DRAFT

## 1. 极简实现方案（原则二，直接复用已内置 `poi-ooxml 5.3.0`）

1. **后端（`dts-analytics`）**：
   - 新增轻量 `ReportWordRenderer`（使用 `XWPFDocument` 将报告标题、段落与表格渲染为 `.docx` 字节流）；
   - 放行 `ReportFactoryService.java:144` `"docx"` 格式并在 `ReportFactoryResource.java:109` 与分析导出端点提供 `format=docx` 下载（复用现有权限与脱敏逻辑）。
2. **前端嵌入**：`ReportFactoryPage.tsx`、`analyticsApi.ts`、`AnalysisEditorPage.tsx`、`analysisApi.ts` 增加「Word (.docx)」下载选项。

## 2. Feature 级统一验证口径（原则三）

- 随 Feature 收口统一测试：生成的 `.docx` 可被 POI 正常解析且中文标题与表格内容完整，前端构建通过。
