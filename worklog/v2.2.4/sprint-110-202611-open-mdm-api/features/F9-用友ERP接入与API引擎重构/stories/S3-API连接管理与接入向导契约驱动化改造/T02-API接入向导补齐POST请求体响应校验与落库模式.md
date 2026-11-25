# F9/S3/T02：API 接入向导补齐 POST 请求体、响应校验与落库模式

归属：[F9](../../README.md) / [S3](README.md) · 类型：前端开发（`dts-platform-webapp`） · 状态：**DRAFT**

---

## 1. 目标与改造内容

消除 H05、H07，在现有 `ApiAccessStep.tsx` 中补齐完整且不臃肿的通用 API 资源配置能力（不新增菜单或页面）：

1. **POST/PUT/PATCH 请求体模板输入**：
   - 当 `apiMethod !== "GET"` 时展示「请求体模板（JSON）」输入框（默认占位 `{}`，提交前做 JSON 语法校验），绑定 `apiBodyTemplateJson` 并透传至 `resource.bodyTemplate`；
   - 更新 `apiRecordPath` 提示文案，与后端 S1/T03 对齐（支持根数组留空/`$` 或点路径如 `data.datas` / `data.items`）。
2. **折叠式「高级响应校验、分页注入与落库设置」面板**（保持简单 GET 场景界面清爽）：
   - **业务响应校验（`responsePolicy`）**：成功布尔字段路径、业务状态码路径与成功码列表、错误信息路径、令牌失效码列表；
   - **分页/游标注入位置**：可选 `URL Query`（默认）或 `JSON Body`；增量游标支持可选时间格式（如 `yyyy-MM-dd HH:mm:ss`）与时区；
   - **全量落库模式（`landing.writeMode`）**：当同步模式为 `full_refresh` 时可选“追加去重（默认）”或“全量覆盖当前资源快照（`replace_snapshot`）”，并提示适用场景。
3. **小样本在线预览支持 `POST`**：
   - 更新 `buildManagedApiConnectionTestRequest()`，不再硬编码 `method: "GET"`，而是按当前表单方法（`GET`/`POST`）、`bodyTemplate`、`recordPath`、`responsePolicy` 发起预览请求；
   - 在预览结果区展示样本数、前 5 条脱敏预览 JSON 及失败时的具体业务错误码与诊断建议。

---

## 2. 影响范围

- `source/dts-platform-webapp/src/pages/foundation/access/ApiAccessStep.tsx`
- `source/dts-platform-webapp/src/pages/foundation/access/accessPlan.types.ts`
- `source/dts-platform-webapp/src/pages/foundation/access/accessPlanPayload.ts`
- `source/dts-platform-webapp/src/pages/foundation/access/shared/ingestionFormHelpers.ts`
- `source/dts-platform-webapp/src/pages/foundation/access/accessPlanPayload.test.ts`

---

## 3. 测试方法与验证标准

- 对应 **S3-TC04、S3-TC05、S3-TC06**：
  1. Vitest 覆盖 `buildAccessPlanApiSourceConfig` / `toAccessPlanFormValues` / `buildManagedApiConnectionTestRequest` 全部新老字段往返转换与非法 JSON 拦截；
  2. 组件测试覆盖 `GET` 隐藏 Body、`POST` 显示 Body、高级配置折叠展开、预览成功与业务失败展示；
  3. 源码契约测试与前端生产构建全绿。
- **执行命令**：
  ```bash
  pnpm --dir source/dts-platform-webapp exec tsc --noEmit
  pnpm --dir source/dts-platform-webapp test -- \
    src/pages/foundation/access/accessPlanPayload.test.ts \
    src/pages/foundation/access/accessPlanOperations.test.ts \
    src/pages/foundation/access/ApiAccessStep.test.tsx
  pnpm --dir source/dts-platform-webapp build
  ```
- **完成标准**：所有单测、契约测试与构建通过；原有数据库/文件/GET API 向导零回归。
