# F9/S3/T02：API 接入向导补请求体输入框

归属：[F9](../../README.md) / [S3](README.md) · 类型：前端（`dts-platform-webapp`） · 状态：**DRAFT**

## 1. 现状

API 接入向导（`ApiAccessStep.tsx`）已经有“请求方法”下拉，可以选 POST，但没有填写请求体的地方。

保存和回显的逻辑已经存在：

- `ingestionFormHelpers.ts:945-947`：把表单项 `apiBodyTemplateJson` 解析为 JSON，写入资源的 `bodyTemplate`。
- `ingestionFormHelpers.ts:1249`：重新打开时把 `bodyTemplate` 格式化回表单项。

页面上只差一个输入框。OPM 首期的请求体固定为 `{}`，必须与小工具签名时使用的请求体逐字一致。

## 2. 做什么

1. 在“记录路径”下方加多行输入框 `apiBodyTemplateJson`，标题为“请求体（JSON）”。
   - 说明：“POST/PUT/PATCH 时发送；用友 OPM 必须与签名时的请求体一致，首期填 `{}`”。
   - 请求方法为 GET 时隐藏这个输入框，已填写的值保留。
2. 修改后触发与其他字段相同的 `onPreviewInputChange`。

## 3. 配套与边界

- 配合 S1/T03 首期默认全量快照替换，向导中以默认折叠的「响应校验与写入方式」面板承载 `responsePolicy`（成功标识路径/值、业务状态码路径/成功码、记录总数路径）与 `landing.writeMode`（`append_dedup` / `replace_snapshot`），并保持非 GET 请求不提供小样本预览。
- 保留已保存的原始请求体字节文本以匹配 OPM 签名；不加只读标记，不做 POST 预览（ADR-F9-08）。

## 4. 测试与完成标准

- `AccessPlanSteps.test.tsx`、`accessPlanPayload.test.ts` 覆盖 S3-TC04、TC05：
  - 选 POST 后显示输入框；
  - 填 `{}` 保存后，资源的 `bodyTemplate` 为空对象，重新打开回显为 `{}`；
  - 非法 JSON 提示错误。
- 完成标准：本机组件测试、类型检查、构建通过，没有新增失败。
