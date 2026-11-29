# F9/S3：连接管理与接入向导补齐 OPM 配置

归属：[F9 用友 ERP 接入](../../README.md) · 状态：**IN_PROGRESS** · 优先级：P0 · 依赖：S1/T02

## 1. 范围

让实施人员能在现有页面里按 [S2/T02 配置说明](../S2-OPM配置方式与凭据工具/T02-OPM连接配置说明与引擎验证.md) 填完 OPM 配置。

- 不新增鉴权方式、菜单、页面或页签。
- 现有数据库、文件、GET API 接入的入口和操作不变。
- 权限沿用现状。

| Task | 内容 | 状态 |
|---|---|---|
| [T01](T01-登录换令牌表单支持OPM填法.md) | “JWT 登录”表单：用户名改为选填；补“过期秒数字段”“登录请求 Content-Type”；加 OPM 填写提示 | DRAFT |
| [T02](T02-API接入向导补请求体输入框.md) | API 接入向导补“请求体”输入框及折叠的“响应校验与写入方式”配置 | DRAFT |

不在本 Story：

- 资源级只读标记表单项。
- POST 预览与“测试连接”改造（ADR-F9-08）。

## 2. 验收场景

| 用例 | 场景 | 通过标准 |
|---|---|---|
| **S3-TC01** | 按配置说明新建 OPM 连接：用户名留空，登录 URL 含 `{{secrets.password}}` 和 URL 参数 | 能保存；保存的配置中没有 `loginBodyTemplate`；密码按托管密钥保存，再次打开不回显 |
| **S3-TC02** | 填写过期秒数字段后保存，再打开 | `expiresInPath` 保存并回显 |
| **S3-TC03** | 现有填了用户名的 JWT 连接 | 保存后登录请求体与改动前一致 |
| **S3-TC04** | 新建 POST 任务，请求体填 `{}`，保存后重新打开 | 请求体回显为 `{}`；保存的资源中 `bodyTemplate` 为空对象 |
| **S3-TC05** | 请求体填非法 JSON | 提示“API Body 模板”格式错误，不保存 |
| **S3-TC06** | 原有入口回归 | 现有 JDBC、文件、GET API 接入可正常新建、编辑；Chrome 95 走查改动的两处表单 |

本机检查命令：

```bash
corepack pnpm@10.28.0 --dir source/dts-platform-webapp exec tsc --noEmit
corepack pnpm@10.28.0 --dir source/dts-platform-webapp exec vitest run \
  src/pages/foundation/access/ConnectionProfileFormModal.test.tsx \
  src/pages/foundation/access/AccessPlanSteps.test.tsx \
  src/pages/foundation/access/accessPlanPayload.test.ts --maxWorkers=2
node --test source/dts-platform-webapp/src/pages/foundation/access/ConnectionProfiles.source-contract.test.ts
corepack pnpm@10.28.0 --dir source/dts-platform-webapp build
```

真实页面证据由 S4/T02 归档。

## 3. 完成标准

- [x] S3-TC01～TC05 由组件测试覆盖并在本机通过；与改动前同基线比较，没有新增失败。
- [ ] S3-TC06 在本机开发页面走查一遍；Chrome 95 结果在 S4/T02 记录。

## 4. 本机验证记录（2026-11-25）

- 前端类型检查、Chrome 95 目标的生产构建、92 项定向组件及流程测试、15 项静态契约检查通过。
- Chrome 158 使用 Chrome 95 目标生产包和本机模拟接口走查 1366×768 和 390×844。连接管理可回显登录令牌有效期和保留原密钥，API 接入向导切换 GET 和 POST 可保留请求体，只有 GET 提供预览。
- Chrome 95 实机和真实用友连接配置、现场页面留待 S4/T02 验收。
