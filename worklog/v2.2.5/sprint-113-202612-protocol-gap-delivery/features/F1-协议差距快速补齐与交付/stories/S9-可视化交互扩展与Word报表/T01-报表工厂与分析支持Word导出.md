# T01：报表工厂与分析支持 Word（.docx）导出

- **唯一标识**：`V225-F1/S9/T01`（溯源原 `sprint-109/F1/S9/T08`）
- **原事项 / Jira**：`PG-057` / [S10DC-303](https://jira.yuzhicloud.com/browse/S10DC-303)；`PG-058` / [S10DC-304](https://jira.yuzhicloud.com/browse/S10DC-304)
- **协议条款**：`2.3.2.8-6`（PDF p.9，GAP-21）
- **波次 / `STAGE1_DONE（基线 origin/v2.2.5 @ 83ef41ca3，阶段 1 源码与本机单测已完成；阶段 2–4 待执行）`

## 1. 极简实现方案（原则二，直接复用已内置 `poi-ooxml 5.3.0`）

1. **后端（`dts-analytics`）**：
   - 新增轻量 `ReportWordRenderer`（使用 `XWPFDocument` 将报告标题、段落与表格渲染为 `.docx` 字节流）；
   - 放行 `ReportFactoryService.java:144` `"docx"` 格式并在 `ReportFactoryResource.java:109` 与分析导出端点提供 `format=docx` 下载（复用现有权限与脱敏逻辑）。
2. **前端嵌入**：`ReportFactoryPage.tsx`、`analyticsApi.ts`、`AnalysisEditorPage.tsx`、`analysisApi.ts` 增加「Word (.docx)」下载选项。

## 2. Feature 级统一验证口径（原则三）

- 随 Feature 收口统一测试：生成的 `.docx` 可被 POI 正常解析且中文标题与表格内容完整，前端构建通过。

## 2026-12-02 二轮复核差距与整改方案（基线 4f6238c41）

### 1. 源码核验发现（基线 `4f6238c41`）

1. **自建报表 / 自助分析 / 报告工厂缺少直接 PDF 导出（`PG-058`）**：
   - `AnalysisResource.java:197-222`、`CardResource.java:585-631`、`QueryExportService.java:214-236`、`ReportFactoryService.java:169-171,201-226` 均未提供直接 **PDF** 导出实现。
2. **大屏服务端 PDF 导出媒体与地图元素失真**：
   - `ScreenResource.java:772-794` → `ScreenServerRenderExportService.java:237-257,615-644,867-889` 对 `image` / `video` / `iframe` 组件仅绘制灰色占位框，对 `map-chart` 组件仅绘制 6 柱摘要图而非真实地图几何轮廓。

### 2. 极简解耦整改方案（原则一 + 原则二）

1. **新增无状态 `ReportPdfRenderer` 统一补齐自建 PDF 导出**：
   - 直接复用 `dts-analytics` 既有 **Apache PDFBox** 依赖与内置 CJK 中文字体（不引入外部无头浏览器或独立渲染微服务），支持 `ExportFormat.PDF` 渲染；
   - 接入 `AnalysisResource`（新增 `POST /{id}/query/pdf` 并复用 `sealCardExport` 权限/水印封口）、`CardResource` 与 `ReportFactoryService`，前端导出菜单同步开放 PDF 格式下载。
2. **增强 `ScreenServerRenderExportService` 真实组件渲染**：
   - 对白名单校验通过的 `image` 资源真实读取并绘制，对 `video` 组件优先渲染其 `poster` 封面图；
   - 对 `map-chart` 组件读取本地离线 GeoJSON（与 `S9/T04` 静态资产口径一致，零外网调用）通过 Java2D `Path2D` 绘制真实地图轮廓；
   - 同时支持可选接收前端高分 Canvas 快照并在服务端统一执行权限/水印封口（`seal`），兼顾复杂组件还原度与安全边界。

### 3. Feature 级统一验证口径（原则三）

- 随 Feature 收口统一测试：自助分析、查询卡片、报告工厂导出 `.pdf` 可由 PDFBox 正常解析且中文排版与权限/水印封口完整；大屏 PDF 导出中白名单图片、视频 `poster`、离线 GeoJSON 地图轮廓（及前端高分快照服务端封口）渲染真实无灰框，前端构建通过。

## 2026-12-04 三轮复核补充（`3d38e596a`）

- **协议 2.3.2.8-6**：自建报表导出 EXCEL、PDF、WORD。
- **R3-10**：报表工厂原无 Excel，卡片原无 Word。`c8bd2ce77` 为报表工厂补 `.xlsx`（`ReportExcelRenderer`：报告页按章节逐行、Markdown 表格展开为单元格，摘要页列运行元数据）；`3d38e596a` 在卡片详情、卡片编辑、语义卡片编辑页补“导出 Word”。分析报表已具备 Word/PDF。
- **当前覆盖**：分析、卡片、语义卡片、报表工厂均可导出 Excel/CSV、Word、PDF；大屏导出 PNG/PDF。
- **验证**：本机单测与源码契约测试通过；两次提交均未在 25.38 构建部署，R3-02/R3-03 待 Chrome 95 复测。
