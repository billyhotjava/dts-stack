# T02：支持原生 Excel 数据标准直接导入

- **唯一标识**：`V225-F1/S1/T02`
- **原事项 / Jira**：`PG-123` / [S10DC-369](https://jira.yuzhicloud.com/browse/S10DC-369)
- **协议条款**：`2.3.2.4-1`（PDF p.6，**GAP-35**）
- **波次 / `STAGE1_DONE（基线 origin/v2.2.5 @ 83ef41ca3，阶段 1 源码与本机单测已完成；阶段 2–4 待执行）`

## 2026-12-02 二轮复核差距与整改方案（基线 4f6238c41）

> **新增背景**：二轮复核发现此前归入“已具备待验收”的 `PG-123` 实际仅支持 CSV 与 ZIP 标准包，缺失原生 Excel（`.xlsx`/`.xls`）模板下载与直接导入能力，升格为 P1 编码项（**GAP-35**）。

### 1. 已核实根因（`4f6238c41`）

1. `DataStandardImportService.java:39-118` 与 `MetadataStandardImportService.java:53-131` 仅支持读取 UTF-8 CSV，不支持 `.xlsx`/`.xls` 工作簿。
2. `StandardPackageImportService.java:99-113` 仅解压读取 `.zip` 标准包。
3. 前端 `StandardPackagePage.tsx:400-418` 与 `StandardsPage.tsx:774-775` 上传组件仅配置 `accept=".zip"`，缺少原生 Excel 直接导入入口与 `.xlsx` 模板下载。
4. 同模块包内已内置具备 Zip-Bomb/XXE 安全防护的 `ModelWorkbookIO.java:23-120` 与 Apache POI 依赖，可直接复用而无需引入第三方依赖或新建表。

### 2. 极简解耦实现方案（原则一 + 原则二）

1. **无状态解析器（`StandardTabularReader`）**：
   - 新增纯函数/无状态工具 `StandardTabularReader`：按文件扩展名/魔数分发，`.xlsx`/`.xls` 复用 `ModelWorkbookIO` / `WorkbookFactory` + `DataFormatter`（保留安全限流与 XXE/Zip-Bomb 防护），`.csv` 走既有 CSV 解析路径，统一输出标准表头与行数据流；
   - `DataStandardImportService` 与 `MetadataStandardImportService` 直接接入 `StandardTabularReader`，保持既有校验、去重与落库状态机零耦合。
2. **模板下载与多 Sheet 标准包**：
   - 新增 `GET /api/modeling/standards/template.xlsx`，生成带标准列头与示例行的原生 `.xlsx` 模板；
   - 扩展 `StandardPackageImportService` 支持多 Sheet `.xlsx` 工作簿直接导入，同时 100% 保留原有 `.zip` 导入路径与既有契约。
3. **前端极简嵌入（`dts-platform-webapp`）**：
   - 更新 `StandardPackagePage.tsx` 与 `StandardsPage.tsx` 上传控件为 `accept=".zip,.xlsx,.csv"`，增加原生 `.xlsx` 模板下载按钮与直接导入入口，保持既有 ZIP 导入流程和错误行展示完全兼容（兼容 Chrome 95）。

### 3. Feature 级统一验证口径（原则三）

- 随 Feature 收口统一验证：
  - 真实 `.xlsx` 与 `.csv` 文件的新增导入、重复编码去重/冲突识别、非法数据精确错误行号返回全部通过；
  - 多 Sheet `.xlsx` 标准包导入与既有 `.zip` 标准包契约测试零回归；
  - `.xlsx` 模板可正常下载并直接填报回传，前端构建与 Chrome 95 兼容通过。
