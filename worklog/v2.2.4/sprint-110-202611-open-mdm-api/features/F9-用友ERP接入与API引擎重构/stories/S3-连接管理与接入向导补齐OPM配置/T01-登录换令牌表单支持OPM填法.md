# F9/S3/T01：登录换令牌表单支持 OPM 填法

归属：[F9](../../README.md) / [S3](README.md) · 类型：前端（`dts-platform-webapp`）+ 后端字段说明 · 状态：**DRAFT**

## 1. 现状

连接表单的“JWT 登录”字段来自前端写死的清单（`dataSources/helpers.tsx` 约 274-320 行，`resolveApiAuthCatalog` 只采用后端返回的启用状态）。与 OPM 填法有三处不合：

1. **用户名必填。** OPM 取令牌不需要用户名和登录请求体。保存逻辑其实已经支持不填：`ConnectionProfileFormModal.tsx:472-477` 在用户名为空时不生成 `loginBodyTemplate`。挡住保存的只是表单的必填校验（同文件约 1010 行）。
2. **没有“过期秒数字段”。** 引擎支持 `expiresInPath`，但表单没有这一项。不填时，引擎先尝试按 JWT 解析过期时间，解析不出就默认缓存 30 分钟。如果用友令牌的有效期短于 30 分钟，又用“HTTP 200 + 业务码”表示令牌失效，就会持续失败。
3. **没有 OPM 填写提示。** 现在的说明是“用户名/密码调用登录接口”，实施人员不知道 OPM 该怎么填。

## 2. 做什么

1. **用户名改为选填**：`username` 去掉 `required`，说明改为“留空时不发送登录请求体（如用友 OPM）”。
   - 后端 `ApiAuthProviderRegistry` 中 `loginBodyTemplate` 的 `required` 同步改为 `false`，只改字段说明。后端没有按这个标记做校验，引擎在模板为空时发送空请求体（`renderSecretTemplate` 对 null 返回空串）。
2. **补“过期秒数字段”**：新增选填项 `expiresInPath`，说明为“登录响应中有效期秒数所在字段，例如 `data.expires_in`；留空时按 JWT 解析，解析不出默认 30 分钟”。
3. **补填写提示**：在“JWT 登录”的说明中加一句“用友 OPM 的填法见配置说明”，链接到交付包中的配置说明 HTML。
4. **核对登录地址校验**：`loginUrl` 的类型为 `url`。逐项确认以下写法可以保存，不被格式校验拦下：
   - 站内相对路径；
   - 带 URL 参数；
   - 含 `{{secrets.password}}`。

   如有拦截，放宽为“相对路径或 http(s) 地址”。

## 3. 测试与完成标准

- `ConnectionProfileFormModal.test.tsx` 覆盖 S3-TC01～TC03：
  - 用户名留空时可以保存，提交的 `auth` 中没有 `loginBodyTemplate`，`secrets.password` 有值；
  - `expiresInPath` 保存后能回显；
  - 填了用户名时，生成的登录请求体与改动前一致。
- 修改前对 `resolveApiAuthCatalog` 和表单提交函数做 GitNexus `impact` 分析。
- 完成标准：本机组件测试、类型检查、构建通过，没有新增失败。
