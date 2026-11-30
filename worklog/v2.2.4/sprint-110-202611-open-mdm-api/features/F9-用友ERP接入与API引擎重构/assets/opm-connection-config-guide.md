# 用友 YonBIP/NCC OPM 连接与数据接入配置说明

归属：[Sprint 110 / F9 用友 ERP 接入](../README.md) · 适用版本：`v2.2.4` · 对象：实施与运维人员

> 本说明对应首期配置型 OPM 方案（ADR-F9-01）：不安装用友 SDK，也不新增专用鉴权代码。通过离线凭据工具计算固定值，再复用 DTS 现有「JWT 登录换令牌」连接与 API 接入向导完成配置。本说明中所有地址、编码、密钥均为占位示例。

---

## 前置准备

开始配置前，确认已取得以下信息（对应 [F9 §6](../README.md#6-待用友确认联调前)）：

1. **网络与协议**：用友测试或正式环境接口基础地址（精确域名或 IP 与端口）、是否启用 HTTPS 及服务端根证书（如为私有 CA）。如用友仅能提供明文 HTTP，须按 ADR-F9-04 办理并留存运维审批记录。
2. **独立交付的 OPM 凭据**：账套编码（`biz_center`）、应用编码（`client_id`）、RSA 公钥（Base64 X.509 文本文件）、应用密钥（`client_secret` 原文，仅通过约定保密渠道获取，禁止写入工单、聊天记录或代码仓）。
3. **接口与响应契约**：接口路径（样件 `/nccloud/api/pim/bi/queryData`）、固定请求体（首期 `{}`）、记录路径（`data.datas`）、令牌路径（`data.access_token`）、令牌有效期字段（如 `data.expires_in`）、业务成功字段与成功码（样件 `success=true`、`code=1000000000`、`data.total`）。
4. **代理与重放确认**：
   - 如用友网关或前置代理为 nginx，确认已开启 `underscores_in_headers on`，避免丢弃 `access_token`、`client_id`、`repeat_check`、`ucg_flag`。
   - 仅当用友明确确认只读查询可安全重放、且固定 `Idempotency-Key` 不会导致网关跨周期或跨查询复用旧响应时，才在默认请求头中添加 `Idempotency-Key: dts-readonly-query`。

---

## 第一步：确认采集服务可访问 ERP

现场网络规则控制内网访问时，可省略 `DTS_INGESTION_API_PRIVATE_TARGETS` 或将其留空。采集服务使用托管连接的基础地址访问内网 ERP，支持 RFC1918 IPv4、IPv6 ULA 及 Tailscale 使用的共享 IPv4 地址（`100.64.0.0/10`）。

需要进一步限定目的地时，可在部署配置中为 `dts-ingestion` 设置以下名单。填入任何一项后，每个内网服务都须以精确的主机和端口列入名单。

```bash
# 单个目标（精确 主机:端口 或 IP:端口；IPv6 使用 [地址]:端口）
DTS_INGESTION_API_PRIVATE_TARGETS=erp-test.example.local:8443

# 多个目标以英文逗号分隔
# DTS_INGESTION_API_PRIVATE_TARGETS=erp-test.example.local:8443,10.20.30.40:8443
```

校验规则：

- 每一项必须为精确 `主机:端口` 或 `IP:端口`（IPv6 为 `[地址]:端口`）；**不接受**网段（如 `10.20.30.0/24:8443`）、通配符（如 `*.example.local:8443`）或省略端口的写法，非法配置会在启动时直接报错。
- 运行时要求请求地址与托管连接的「基础地址」**严格同源**。内网主机的所有 DNS 结果都须属于支持的内网地址。混合公私网解析、环回、链路本地、Tailscale 保留服务地址及已知云元数据地址均会被拦截。
- 私网 HTTPS 强制校验服务端证书（`verifyTls=true`）；如为企业内部 CA，须将 CA PEM 证书导入托管密钥。

如变更名单，经用户确认后按正式部署流程重新创建 `dts-ingestion` 容器，使新环境变量生效。

---

## 第二步：离线运行 OPM 凭据工具

在具备 JRE 21（正式交付包提供预编译 JAR）或 JDK 21 的受控终端中，将用友提供的 **单行纯 Base64 X.509 公钥**（不含 `-----BEGIN PUBLIC KEY-----` 头尾与折行）保存为临时文本文件（例如 `/tmp/erp-pub.txt`，用后清理），运行工具（不依赖任何第三方 jar，也不连接网络）：

```bash
# 方式一：仅安装 JRE 21（正式交付包推荐，位于 <部署目录>/tools/yonbip-opm/）
java -jar tools/yonbip-opm/OpmCredential.jar \
  --biz-center <账套编码> \
  --client-id <应用编码> \
  --public-key-file /tmp/erp-pub.txt

# 方式二：安装完整 JDK 21（直接运行单文件源码）
java tools/yonbip-opm/OpmCredential.java \
  --biz-center <账套编码> \
  --client-id <应用编码> \
  --public-key-file /tmp/erp-pub.txt
```

- 终端提示 `输入应用密钥（输入不回显）:` 后输入应用密钥并回车。**禁止**将应用密钥作为命令行参数传入。
- 如业务请求体不是 `{}`，可附加 `--body '<请求体原文>'`。首期固定为 `{}`，省略 `--body` 即可。

工具会依次输出三段内容：

1. **登录 URL**（已内置托管密钥占位符 `{{secrets.password}}`，不含密钥原文或密文）：
   ```text
   /nccloud/opm/accesstoken?grant_type=client_credentials&client_id=<应用编码>&biz_center=<账套编码>&client_secret={{secrets.password}}&signature=<令牌签名>
   ```
2. **登录密码（托管密钥）**：单次 URL 编码后的 RSA-OAEP 密文，**与应用密钥等价**，仅能粘贴进连接表单的「登录密码」框，严禁录屏、留存日志或写入普通字段。
3. **默认请求头** JSON（默认不含 `Idempotency-Key`）：
   ```json
   {
     "client_id": "<应用编码>",
     "signature": "<{} 的业务签名>",
     "repeat_check": "Y",
     "ucg_flag": "y",
     "Content-Type": "application/json;charset=utf-8"
   }
   ```

> 说明：由于 RSA-OAEP 包含随机数，每次运行工具输出的「登录密码（托管密钥）」会变化，服务端均可正常解密；两个签名在相同输入下保持不变。操作完成后请及时清理终端滚屏和临时公钥文件。

---

## 第三步：在「连接管理」新建 API 连接

进入 DTS 平台 **数据集成 → 连接管理**，新建「HTTP / REST API」连接，鉴权方式选择 **JWT 登录（用户名密码）**（`jwtLogin`），按如下对照表填写：

| 表单项 | 填写值 | 说明 |
|---|---|---|
| 连接名称 | 如 `用友ERP-OPM-测试` | 按环境清晰区分 |
| 基础地址 | `https://<用友主机>:<端口>` | 填写采集服务能访问的 ERP 地址。若配置了名单，主机和端口须与名单项一致 |
| 允许明文 HTTP | 默认关闭 | 仅在用友无法提供 HTTPS 且已留存运维审批记录时开启（ADR-F9-04） |
| 鉴权方式 | `JWT 登录（用户名密码）` | 底层对应 `jwtLogin` |
| 登录地址 | 粘贴工具输出的 **登录 URL** | 含 `client_secret={{secrets.password}}`；禁止直接写入明文或密文，保存校验会自动拦截 |
| 登录请求方法 | `POST` | 与用友 OPM 取令牌端点一致 |
| 登录请求 Content-Type | 选择「表单」（`application/x-www-form-urlencoded`） | 与用友 SDK 发送的空请求体表单格式一致 |
| 登录用户名 | **留空** | 留空时 DTS 不生成 `loginBodyTemplate`，发送空请求体 |
| 登录密码 | 粘贴工具输出的 **登录密码（托管密钥）** | 由 DTS 托管加密存储，再次打开编辑页面时不回显；后续编辑如不更换密钥保持留空即可 |
| Token JSON 路径 | `data.access_token` | 对应 OPM 令牌响应结构 |
| 过期秒数字段 | `data.expires_in` | 按用友实际返回字段填写；若响应不含有效期则留空（默认缓存 30 分钟） |
| Token 注入位置 | `自定义请求头`（`header`） | OPM 通过自定义请求头传递令牌 |
| Token Header 名 | `access_token` | 与 OPM 协议一致 |
| 默认请求头（在弹窗底部展开 **「高级配置」** 折叠面板） | 粘贴工具输出的 **默认请求头 JSON** | HTTP 401 鉴权失效会自动清缓存并重登重放一次；仅在用友确认只读重放及去重行为且需要开启 5xx/网络重试时，才额外添加 `"Idempotency-Key": "dts-readonly-query"` |

保存连接后，重新打开确认「登录地址」「过期秒数字段」「登录请求 Content-Type」正确回显，且「登录密码」为空（提示「留空保持已有密钥不变」）。

> 注意：当前连接管理里的「测试连接」按钮仅发送 GET 请求，不适用于 OPM POST 业务接口（ADR-F9-08）。请勿以「测试连接」结果判定 OPM 配置成败，继续完成第四步并通过手动执行一次任务来核验。

---

## 第四步：在「API 接入向导」新建接入任务

进入 **数据集成 → 数据接入 → 新建接入任务**，选择上一步创建的 OPM 连接：

| 表单项 | 填写值 | 说明 |
|---|---|---|
| 同步模式 | **全量**（`full_refresh`） | 首期全量快照替换仅支持无分页全量采集 |
| 资源标识 | 如 `erp_budget_exec` | 英文标识，用于元数据与回执记录 |
| 目标表 | 专用空 ODS 表，如 `ods_api_erp_budget_exec` | **必须为本任务独占的物理空表**，不可与其他任务共用 |
| 请求方法 | `POST` | 切至 `POST` 后显示请求体输入框，并隐藏仅面向 `GET` 的小样本预览按钮 |
| 路径 | `/nccloud/api/pim/bi/queryData` | 相对路径，与连接基础地址拼接 |
| 记录路径 | `data.datas` | 对应 OPM 响应中的记录数组 |
| 请求体（JSON） | `{}` | **必须与第二步运行工具签名时的 `--body` 原文逐字一致** |
| 分页参数 / 增量游标 | **全部留空** | 首期单资源全量快照禁止配置分页和游标 |

展开向导下方的 **「响应校验与写入方式」** 折叠面板，按用友确认的响应契约填写：

| 表单项 | 填写值（样件参考） | 说明 |
|---|---|---|
| 成功标识路径 | `success` | 必须与「成功标识值」成对填写 |
| 成功标识值 | `true` | 校验返回布尔值 `true` |
| 业务状态码路径 | `code` | 必须与「业务成功状态码」成对填写 |
| 业务成功状态码 | `1000000000` | 按用友实际成功码填写 |
| 记录总数路径 | `data.total` | 须返回非负整数，发布前会校验与实际拉取行数严格一致 |
| 写入方式 | **全量快照替换**（`replace_snapshot`） | 默认 `allowEmptySnapshot=false`，拒绝空快照误清空旧数据 |

保存任务后，点击 **手动执行** 触发首次采集，在任务执行记录和 ODS 目标表中核对行数、字段内容、金额精度及重复记录数。

---

## 第五步：变更维护与常见故障排查

| 现象 / 报错 | 常见原因 | 处理方式 |
|---|---|---|
| 保存连接时报 `loginUrl.client_secret` 敏感明文拦截 | 直接把加密密钥粘贴进了登录地址 | 保持登录地址为 `client_secret={{secrets.password}}`，将加密密钥粘贴到「登录密码」框 |
| 报错 `API_RUNTIME_BLOCKED_URL` | 请求跨源、内网明文 HTTP 未开启 `allowHttp`、DNS 返回特殊地址或混合公私网地址，或已启用的名单未包含目标 | 核对连接的基础地址、协议和 DNS 结果。若启用了名单，检查精确的 `主机:端口` |
| 报错 `API_RUNTIME_TLS` | 私网 HTTPS 关闭了证书校验，或未导入内部根证书 | 私网 HTTPS 强制校验证书；将用友根证书 PEM 录入托管密钥并重新执行 |
| 取令牌返回 401 或业务报签名错误 | 账套编码、应用编码、公钥、应用密钥或请求体与工具输入不一致 | 核对参数后重新运行 `OpmCredential.java`，更新连接的登录 URL、登录密码和默认请求头 |
| 用友端报错缺少 `access_token` / `client_id` 请求头 | 用友前置 nginx 默认丢弃带下划线的请求头 | 请用友侧在对应代理配置开启 `underscores_in_headers on` |
| 报错 `API_RUNTIME_BUSINESS_ERROR` | HTTP 200 但 `success` 或 `code` 未命中成功条件（或令牌提前失效返回业务失败） | 核对响应契约；如因令牌提前失效，联系用友确认真实有效期并更新「过期秒数字段」 |
| 报错 `API_SNAPSHOT_INCOMPLETE` / `API_SNAPSHOT_EMPTY_REJECTED` | 实际返回行数与 `data.total` 不一致，或响应为空数组且未允许空快照 | 此时 DTS 已自动回滚并保留上一成功批次；联系用友排查接口总数或数据范围 |
| 报错 `API_SNAPSHOT_TARGET_SHARED` / `API_SNAPSHOT_SCOPE_CHANGED` | 目标表已有其他任务/未知归属数据，或修改了已冻结的接口路径/查询条件/校验策略 | 为新任务或新查询范围指定全新的独占空 ODS 表 |
| 更换了用友应用密钥或公钥 | 凭据轮换后旧签名/密文失效 | 重新运行 `OpmCredential.java`，更新登录 URL、登录密码和默认请求头；DTS 会在凭据变更后自动隔离并刷新令牌缓存 |
| 更换了业务请求体 | 请求体变动导致 `signature` 不匹配 | 使用 `--body '<新请求体>'` 重新运行工具更新默认请求头，并保证任务「请求体（JSON）」与其逐字一致 |
