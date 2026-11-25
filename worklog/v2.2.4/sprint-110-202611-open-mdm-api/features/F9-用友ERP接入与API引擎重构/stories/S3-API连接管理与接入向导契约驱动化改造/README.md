# F9/S3：API 连接管理与接入向导契约驱动化改造

归属：[F9 用友 ERP 接入与 API 采集引擎去硬编码重构](../../README.md) · 状态：**DRAFT** · 优先级：P0 · 依赖：S1/T01～T04、S2/T02

---

## 1. 使用场景与改造范围

消除前端 API 连接管理与数据接入向导中的硬编码，使整个配置体验由后端契约元数据驱动，在不为任何单一厂商定制特化页面的前提下，即可顺畅配置用友 ERP 及任意第三方 REST/OPM API：

1. **连接管理（`ConnectionProfileFormModal.tsx` + `helpers.tsx`）**：
   - `resolveApiAuthCatalog()` 改为以 `/api/ingestion/api/auth-providers`（后端 `ApiAuthProviderRegistry`）返回列表为主驱动渲染字段，支持 `text`/`password`/`url`/`textarea`/`select`/`json` 字段类型、默认值、条件显隐（如 `grantType=password` 时展示用户名/密码）与敏感字段 `secretRef` 托管；前端静态目录仅作离线兜底与中文文案补充，**不再丢弃后端新增的 Provider**；
   - 移除 `ConnectionProfileFormModal.tsx` 对 `jwtLogin` 的硬编码特判，改为按字段元数据序列化；
   - 改造“测试已保存连接”：不再写死发 `GET /`，而是由后端根据连接鉴权策略执行 `probeConnection`（或使用连接上可选配置的探活相对路径/方法）。
2. **API 接入向导（`ApiAccessStep.tsx` + `accessPlanPayload.ts` + `ingestionFormHelpers.ts`）**：
   - 当请求方法为 `POST`/`PUT`/`PATCH` 时展示 **请求体模板（JSON）** 编辑器（默认 `{}`，实时校验 JSON 格式）；
   - 在可折叠的「高级响应与落库配置」区中提供：
     - **业务响应校验（`responsePolicy`）**：可选填成功布尔路径、状态码路径与成功值、错误信息路径、令牌失效码；
     - **分页/游标注入位置**：可选 `URL Query`（默认）或 `JSON Body`（支持点路径），时间游标支持填自定义格式与时区；
     - **全量落库模式（`landing.writeMode`）**：`full_refresh` 时可选“追加去重（默认）”或“全量覆盖当前资源快照（`replace_snapshot`）”；
   - 修复 `buildManagedApiConnectionTestRequest` 写死 `method: "GET"` 的限制，改为按用户当前所选方法（支持 `GET`/`POST`）、`bodyTemplate`、`recordPath`、`responsePolicy` 发起小样本在线预览并展示前 5 条样本 JSON。

---

## 2. Task 列表

| Task | 内容摘要 | 消除的写死项 | 状态 |
|---|---|---|---|
| [T01](T01-连接管理鉴权表单契约驱动与连接级探活.md) | `resolveApiAuthCatalog` 契约主驱动动态表单（含 `textarea`/`select`/默认值/条件展示）、去除 `jwtLogin` 硬编码、连接级探活不再写死 `GET /` | H02、H05 | DRAFT |
| [T02](T02-API接入向导补齐POST请求体响应校验与落库模式.md) | 接入向导补齐 `bodyTemplate`、`responsePolicy`、分页/游标注入位置、`landing.writeMode` 配置，以及 `POST` 小样本在线预览 | H05、H07 | DRAFT |

---

## 3. 测试方法

### 3.1 测试分层与执行命令

1. **TypeScript 类型检查与代码规范检查**：
   ```bash
   pnpm --dir source/dts-platform-webapp exec tsc --noEmit
   pnpm --dir source/dts-platform-webapp lint
   ```
2. **前端单元测试与组件测试（Vitest + Testing Library）**：
   ```bash
   pnpm --dir source/dts-platform-webapp test -- \
     src/pages/foundation/access/accessPlanPayload.test.ts \
     src/pages/foundation/access/accessPlanOperations.test.ts \
     src/pages/foundation/access/ConnectionProfileFormModal.test.tsx \
     src/pages/foundation/access/ApiAccessStep.test.tsx
   ```
3. **源码契约测试与生产包构建验证**：
   ```bash
   pnpm --dir source/dts-platform-webapp test:contracts
   pnpm --dir source/dts-platform-webapp build
   ```
4. **浏览器交互走查（含 Chrome 95 兼容性检查）**：
   - 在本地/测试环境使用 Playwright 或 Chromium 95 走通四态（加载中 / 契约不可用报错 / 空表单 / 成功保存与样本预览）及编辑回显（确认敏感密钥不回显明文、留空不覆盖旧密钥）。

### 3.2 核心测试用例矩阵

| 用例编号 | 测试类型 | 测试场景与输入条件 | 断言与通过标准 |
|---|---|---|---|
| **S3-TC01** | 单元测试（契约驱动） | Mock `/api/ingestion/api/auth-providers` 返回内置 Provider + `yonbipOpm` + 一个未知新 Provider `futureCustomAuth` | 下拉框展示全部后端已启用 Provider；切换至 `yonbipOpm` 动态渲染账套、`clientId`、`clientSecret`（密码框）、`publicKey`（文本域）、`secretLevel`（下拉框）；切换 `futureCustomAuth` 也能按字段元数据渲染，无需改前端代码 |
| **S3-TC02** | 组件测试（密钥托管与编辑回显） | 新建 `yonbipOpm` 连接并提交 → 重新打开编辑弹窗不改 `clientSecret` 直接保存 | 新建请求中 `clientSecret` 放入 `secrets` 且 `props.auth.secretRefs` 正确映射；编辑态密码框不回显明文，留空保存时不清空后端已有密钥 |
| **S3-TC03** | 组件测试（连接级探活） | 点击已保存 `yonbipOpm` 连接的“测试已保存连接” | 发出的请求不再写死 `{path:"/", method:"GET"}`，而是走连接探活接口；成功展示 `connected=true` 与耗时，失败展示后端返回的友好诊断文案 |
| **S3-TC04** | 单元测试（Payload 构造） | 在 `ApiAccessStep` 选 `POST`、填 `/nccloud/api/pim/bi/queryData`、Body `{}`、`recordPath=data.datas`、`responsePolicy`、`writeMode=replace_snapshot` | `buildAccessPlanApiSourceConfig()` 与 `toAccessPlanFormValues()` 往返转换无字段丢失；非法 JSON Body 在提交前被表单校验拦截；`buildManagedApiConnectionTestRequest()` 正确携带 `method: "POST"`、`bodyTemplate` 与 `responsePolicy` |
| **S3-TC05** | 组件测试（小样本预览四态） | 点击“测试并预览小样本”，分别模拟：① 成功返回 115 条（展示前 5 条样本）；② HTTP 200 业务失败（后端返回 `connected=false` + 错误码/消息）；③ 路径含敏感参数（如 `?access_token=xx`） | 成功态展示样本条数与 JSON 预览；失败态显示清晰告警原因而不显示“连接成功 0 条”；路径含敏感 Query 参数时前端校验拦截 |
| **S3-TC06** | 回归测试（原有向导与权限） | 分别打开 JDBC、文件接入、原有 GET + Bearer Token API 任务编辑页 | 原有向导表单、菜单层级、角色入口与提交契约 100% 保持兼容，不裁剪或破坏现有页面功能 |

---

## 4. 完成标准

- [ ] 前端无硬编码厂商鉴权分支，新增后端鉴权 Provider 可自动渲染；
- [ ] S3-TC01～S3-TC06 全部通过，`tsc --noEmit`、Vitest、源码契约测试与生产构建全部绿灯；
- [ ] Chrome 95 下页面交互与样式正常无报错。
