# F9/S2/T02：OPM 连接配置说明与引擎验证

归属：[F9](../../README.md) / [S2](README.md) · 类型：配置说明与验证 · 状态：**DRAFT** · 依赖：S1/T01、S1/T02、S2/T01

## 1. 配置说明

已编写面向实施人员的配置说明，放置在本 Feature 的 `assets/` 下（含离线单文件 HTML，可直接用现场麒麟浏览器打开）：

- Markdown 版：[opm-connection-config-guide.md](../../assets/opm-connection-config-guide.md)
- 离线 HTML 版：[opm-connection-config-guide.html](../../assets/opm-connection-config-guide.html)

配置要点摘要如下：

**第一步：确认采集服务可访问 ERP**

现场网络已控制内网访问时，省略以下变量或将其留空。如需限定可访问的内网服务，按下例在部署配置中设置精确名单。

```
DTS_INGESTION_API_PRIVATE_TARGETS=erp-test.example.local:8443
```

改动通过正式交付包和部署流程生效，不直接改运行中的容器。

**第二步：运行小工具**

运行 [S2/T01](T01-OPM离线凭据工具.md) 的小工具，取得登录地址、加密密钥和默认请求头。

**第三步：新建连接**

在“连接管理”中新建 API 连接，鉴权方式选“JWT 登录换令牌”：

| 表单项 | 填写 |
|---|---|
| 基础地址 | 用友地址，例如 `https://<用友主机>:<端口>`；只有 HTTP 时打开“允许明文 HTTP”，并附审批记录（ADR-F9-04） |
| 登录 URL | 小工具输出的登录地址（含 `{{secrets.password}}`） |
| 登录方法 | `POST` |
| 登录请求 Content-Type | `application/x-www-form-urlencoded`，与用友 SDK 的空请求体一致 |
| 登录用户名 | **留空**。留空时不生成登录请求体（S3/T01） |
| 登录密码 | 小工具输出的加密密钥 |
| Token JSON 路径 | `data.access_token` |
| 过期秒数字段 | `data.expires_in`；用友确认的字段名不同时按实际填写，没有该字段时留空，默认缓存 30 分钟 |
| Token 注入位置 | `header` |
| Token Header 名 | `access_token` |
| 默认请求头 | 小工具输出的 JSON。仅在用友确认只读重放与固定值的去重行为后添加 `Idempotency-Key: dts-readonly-query` |

**第四步：新建接入任务**

在 API 接入向导中填写：

| 表单项 | 填写 |
|---|---|
| 请求方法 | `POST` |
| 路径 | `/nccloud/api/pim/bi/queryData` |
| 请求体 | `{}`，必须与小工具签名时使用的请求体逐字一致（S3/T02） |
| 记录路径 | `data.datas` |
| 同步模式 | 全量 |

**常见问题**

| 现象 | 处理 |
|---|---|
| 更换了应用密钥或公钥 | 重新运行小工具，更新登录 URL、登录密码和默认请求头 |
| 更换了请求体 | 重新运行小工具，用新请求体计算业务签名 |
| 取令牌返回 401 或签名错误 | 先核对账套编码、应用编码是否与小工具输入一致，再请用友查看服务端日志 |
| 请求头缺失（用友端报未传 `access_token`） | 检查用友侧代理是否开启 `underscores_in_headers on` |

**说明**

- “测试连接”目前只发 GET，对 OPM 意义不大（ADR-F9-08）。首期用“手动执行一次 + 检查 ODS 结果”确认配置。
- 加密密钥与应用密钥等价，只能填在密码框里，不得写进登录 URL、默认请求头或其他普通配置项。

## 2. 引擎验证

[核对记录 §5](../../assets/opm-sdk-check/README.md#5-现有引擎直接调用模拟-opm-服务端6-项通过) 已证明现有引擎只靠配置即可调用 OPM。S1 完成后，按上面的正式写法重跑一次：

- 登录 URL 用 `{{secrets.password}}`，加密密钥放在 `secrets`。
- 本机地址通过测试用的 `private-targets` 放行，不再打开测试专用开关。
- 两个签名和加密密钥改用 S2/T01 小工具生成，不再用 SDK。

## 3. 完成标准

- 引擎验证 6 项全部通过（S2-TC04），日志与报错检查通过（S2-TC05，与 T03 共用）。结果写入核对记录，并注明受测提交。
- 配置说明经一名未参与开发的实施人员按步骤操作一遍，记录遇到的问题并修正。

## 4. 本机验证记录（2026-11-25）

- 配置说明已交付 [opm-connection-config-guide.md](../../assets/opm-connection-config-guide.md) 与 [opm-connection-config-guide.html](../../assets/opm-connection-config-guide.html)。
- 正式写法引擎验证（S2-TC04，9/9 通过）与日志/异常防泄露扫描（S2-TC05）已在本机通过，详见 [核对记录 §7](../../assets/opm-sdk-check/README.md#7-s2t02-正式写法引擎复验与安全基线2026-11-259-项通过)。
- 待完成：未参与开发的实施人员独立演练与现场交付核对。
