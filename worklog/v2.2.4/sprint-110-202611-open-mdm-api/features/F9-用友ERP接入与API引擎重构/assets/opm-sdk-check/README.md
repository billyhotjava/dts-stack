# 用友 OPM SDK 反编译与实测核对记录（2026-11-25）

归属：[F9](../../README.md) · 用途：确认首期 OPM 协议细节，并验证现有引擎只靠配置即可调用。这份记录只用了合成密钥，没有使用用友样件中的真实凭据。

## 1. 对象与工具

| 项目 | 内容 |
|---|---|
| 被核对文件 | `worklog/v2.2.4/s10/req/erp/demo/src/OpenAPIUtil-1.0.0.jar`，sha256 `2e653ed7956f31011ffb181064fa1ed8ed548cb77a68c660f536de80ee352723`，jar 内时间 2021-08-26 |
| 核对类 | `nccloud.open.api.auto.token.cur.utils.APICurUtils`，即样件 `OpenAPITest.java` 使用的“2021.05 及以后版本” |
| 反编译 | CFR 0.152（Maven Central `org.benf:cfr:0.152`，sha1 已核对），并用 `javap -c` 对照字节码 |
| 运行依赖 | SDK 运行需要 `fastjson 1.2.83`、`commons-codec`。仅本机测试使用，不进入任何生产依赖 |
| 运行环境 | 本机 JDK 21.0.10，仓库提交 `ac91bad56` |
| 测试程序 | [OpmVerify.java](OpmVerify.java)：本机起模拟 OPM 服务端，让官方 SDK 真实发起取令牌和业务请求，抓取请求后与纯 JDK 的独立实现逐项比对 |

复现命令（在不含 jar 解压内容的空目录执行）：

```bash
CP=<OpenAPIUtil-1.0.0.jar>:<fastjson-1.2.83.jar>:<commons-codec-1.19.0.jar>
javac -encoding UTF-8 -cp $CP -d out OpmVerify.java && java -cp out:$CP OpmVerify
```

## 2. 反编译确认的协议

**取令牌（`getTokenByClient`）**

- `POST {baseUrl}nccloud/opm/accesstoken`。`Content-Type: application/x-www-form-urlencoded`，请求体为空字符串。
- 参数全部拼在 URL 上：`grant_type=client_credentials`、`client_id`、`biz_center`、`client_secret`、`signature`。
  - 只有 `client_secret` 做单次 URL 编码，其他值原样拼接。
  - 参数顺序取决于 HashMap，没有固定顺序。
- `client_secret` 的加密方式：
  - 算法为 `RSA/ECB/OAEPWithSHA-256AndMGF1Padding`，并显式传 `MGF1ParameterSpec("SHA-256")`。
  - 明文按 117 字节切块分别加密，拼接后用 Base64 编码。
  - 明文按平台默认字符集取字节。
- `signature = getSHA256(client_id + client_secret原文 + pubKey, pubKey)`。
- 令牌响应由 fastjson 解析为 `{success, code, message, data}`，只读取 `data.access_token` 和 `data.security_key`，**不读取有效期**。
- `grant_type` 为 password 和 refresh_token 时签名原文不同，分别多拼 `user_name + pwd` 或 `refresh_token`，首期不用。

**签名（`SHA256Util.getSHA256(str, key)`）**

1. `SecureRandom.getInstance("SHA1PRNG")`，先 `setSeed(key.getBytes())`，再取 16 字节盐。
2. 盐用 commons-codec Base64 编码，去掉 `\r`、`\n`。
3. 对 `str + 盐` 的 UTF-8 字节做 SHA-256，输出小写十六进制。

这里的盐只由公钥决定，所以**同样的输入每次签名都相同**，签名里没有时间戳或随机数。

**业务请求（`getAPIRetrun`）**

- `POST {baseUrl}{apiUrl}`，URL 上没有参数。`Content-Type: application/json;charset=utf-8`。
- 请求头依次为：`access_token`、`client_id`、`signature`、`repeat_check: Y`、`ucg_flag: y`。
- `signature = getSHA256(client_id + 请求体原文 + pubKey, pubKey)`：
  - 签名原文不含 `access_token`。
  - 签名在 L1～L4 加密或压缩**之前**计算。
- 请求体在 L0 时就是原文，按 UTF-8 发送。
- 返回值是原始响应文本：按行读取，每行末尾补 `\r\n`。HTTP 非 2xx 时读错误流，不抛异常。

**其他**

- `init` 固定拼接 `http://ip:port/`，SDK 只支持明文 HTTP。
- SDK 只设置 50 秒连接超时，没有读超时。
- client 模式下，`init` 传入的 `user_name`（样件中的 `ncc_user`）不参与任何请求。
- `Decryption.priDecrypt` 固定按 128 字节拆块，只适用于 1024 位密钥。DTS 只做加密，不使用它。

## 3. 实测结果（28 项全部通过）

| 类别 | 核对内容 | 结果 |
|---|---|---|
| 签名 | 空串、`{}`、多字段、含中文 JSON、取令牌原文 5 组向量，SDK 与独立实现逐字一致 | 通过 |
| 签名 | 同一输入多次计算相同。固定公钥在 3 个独立 JVM 进程中结果一致，其中一个进程改用 `-Djava.security.egd=file:/dev/urandom` | 通过 |
| RSA | 2048 位密钥、167 字节密钥原文（拆为 2 块，密文 512 字节）：SDK 密文可由独立私钥按 256 字节拆块还原；DTS 独立加密也可还原 | 通过 |
| RSA | 不显式传 OAEP 参数时 JDK 默认 MGF1 用 SHA-1，无法解密 SDK 密文。**实现时必须显式传 `MGF1ParameterSpec.SHA256`** | 已确认 |
| RSA | SDK 自带 `priDecrypt` 对 2048 位密钥失败，与 DTS 无关 | 已确认 |
| 取令牌 | 方法、路径、Content-Type、空请求体；URL 参数正好 5 个；没有 username/usercode；`client_secret` 单次 URL 解码后可还原；签名正确 | 通过 |
| 业务请求 | 方法、路径、无 URL 参数、Content-Type；`access_token`、`client_id`、`signature`、`repeat_check`、`ucg_flag` 均在请求头；请求体为 UTF-8 原文；签名为 `client_id + 请求体 + 公钥`，不含令牌 | 通过 |
| 返回 | SDK 返回原始响应正文，末尾带 CRLF | 已确认 |

## 4. 对 F9 方案的结论

1. 协议的三个特点决定了首期可以不写 OPM 鉴权代码：
   - 业务签名只由“应用编码 + 请求体 + 公钥”决定，请求体固定为 `{}` 时签名是常量。
   - 取令牌的 5 个 URL 参数都不随时间变化。
   - URL 参数不参与签名。
2. 因此首期用离线小工具（[S2/T01](../../stories/S2-OPM配置方式与凭据工具/T01-OPM离线凭据工具.md)）算出固定值，再用现有“登录换令牌”加默认请求头配置（[S2/T02](../../stories/S2-OPM配置方式与凭据工具/T02-OPM连接配置说明与引擎验证.md)）。小工具实现时必须注意：
   - OAEP 参数要显式传入。
   - `SHA1PRNG` 固定使用 `SUN` 提供方。
   - 公钥、密钥按 UTF-8 取字节。样件公钥是 ASCII，与 SDK 结果相同。
3. 请求体相同时签名不变，**签名本身不能防重放**。`repeat_check=Y` 的含义要向用友确认：重复的 `{}` 查询、重试和每日重拉会不会被拒绝。
4. 业务认证请求头名称带下划线。如果用友在 NCC 前面加 nginx 做 HTTPS 代理，nginx 默认丢弃带下划线的请求头，需开启 `underscores_in_headers on`。
5. SDK 不读取令牌有效期。真实令牌响应里是否有 `expires_in`、令牌失效时返回什么，要从用友测试端取得报文。
6. 本记录不能替代 84.99 鲲鹏正式镜像中的验证，也不能替代与用友真实测试端的联调，二者见 [S4/T02](../../stories/S4-用友ERP明细接口配置接入与端到端验收/T02-用友真实环境联调四阶段交付与数据核对.md)。

## 5. 现有引擎直接调用模拟 OPM 服务端（6 项通过）

测试程序：[OpmViaJwtLoginCheck.java](OpmViaJwtLoginCheck.java)。

- **测试方法**
  - 不改引擎代码，直接实例化现有 `ApiHttpEngine`，提交 `bdeb4ae17`，`ApiHttpEngine.java` 自 2026-11-22 未改动。
  - 只用现有 `jwtLogin` 和 `defaultHeaders` 配置。
  - 加密密钥和两个签名由官方 SDK 预先算好，模拟“运维用小工具离线计算一次”。
  - 模拟服务端用测试私钥解密 `client_secret`，并逐项校验签名和请求头，任何一项不符都返回失败。
- **测试取舍**
  - 为了只验证配置是否可行，测试里把加密密钥直接写在登录地址中。正式做法是改用 `{{secrets.password}}` 引用托管密钥，见 S1/T02。
  - 本机地址用测试专用开关放行，正式做法见 S1/T01。

复现命令（在包含 dts-ingestion 编译产物和依赖的类路径下执行）：

```bash
javac -encoding UTF-8 -cp $CP -d out OpmViaJwtLoginCheck.java
java -cp out:$CP com.yuzhi.dts.ingestion.service.etl.api.OpmViaJwtLoginCheck
```

| 核对内容 | 结果 |
|---|---|
| 取令牌请求通过严格校验：密钥可解密，签名正确 | 通过 |
| 业务请求通过严格校验，取到 115 行 | 通过 |
| 第二次执行复用缓存的令牌，不再登录 | 通过 |
| 业务请求返回 401 后，重新登录并重试成功（依赖默认请求头中的 `Idempotency-Key`） | 通过 |
| `success=false` 且 `data=null` 时任务失败 | 通过 |
| 失败信息中不含响应里的 `errorStack` 内容 | 通过 |

**两项观察（不判定为失败）**

- 现有登录请求固定发送 `Content-Type: application/json`，请求体为空，而 SDK 用表单格式。模拟服务端对此不做校验，用友是否接受需在测试端确认（F9 §6 第 6 项）。
- 用友返回 `success=false` 但带有 `data.datas=[]` 时，现有引擎按“成功、0 行”处理（F9 问题 H04）。追加方式下不会写入任何数据；如果实施全量快照替换，默认拒绝空快照（S1/T03）。

## 6. 离线凭据工具本机复核

`tools/yonbip-opm/OpmCredential.java` 在本机 JDK 21.0.13 使用合成 2048 位 RSA 密钥对验证。分别用短应用密钥、多块 UTF-8 应用密钥，以及 `{}`、含中文的 JSON 请求体组成四组输入。两种签名均逐字匹配仓库内用友 SDK。工具输出的密码单次 URL 解码后，按私钥实际模长拆块并使用独立 JDK 实现解密，四组均还原原文。用同一独立实现解密 SDK 密文也还原原文。登录 URL 保留托管密钥引用，应用密钥原文未出现在命令行参数和输出中。

本次复核只覆盖工具及当前 SDK 样件。托管连接到落库的集成、用友测试接口与正式 ARM64 运行结果，按 [S4](../../stories/S4-用友ERP明细接口配置接入与端到端验收/README.md) 登记。

## 7. S2/T02 正式写法引擎复验与安全基线（2026-11-25，9 项通过）

- **受测基线**：`origin/v2.2.4` 提交 `575351570`（含 F9 核心提交 `8797708a3`）+ 本机补齐测试改动，本机 JDK 21.0.13。
- **引擎验证（S2-TC04）**：[OpmViaJwtLoginCheck.java](OpmViaJwtLoginCheck.java) 已升级为正式写法并重跑通过（9 通过 / 0 失败）：
  - 不依赖任何用友 SDK；直接子进程调用 `tools/yonbip-opm/OpmCredential.java`（标准输入读取密钥）生成登录 URL（含 `{{secrets.password}}`）、加密密钥和默认请求头。
  - 关闭 `allowNonGlobalTargetsForTests` 测试开关，绑定本机真实 RFC1918 私网接口，经正式 `private-targets` 精确放行同源主机与端口；校验未登记同 IP 别名主机被 `API_RUNTIME_BLOCKED_URL` 拒绝。
  - 验证 `application/x-www-form-urlencoded` 空体取令牌（RSA-OAEP-SHA256 真解密 + 独立 SHA-256 签名校验）、业务取数 115 行及声明总数一致、令牌复用、401 重登恢复（含 `Idempotency-Key` 演练场景）、`success=false` 且 `data=null` 失败且不含 `errorStack`、`success=false` 且 `data.datas=[]` 经 `responsePolicy` 拦截为 `API_RUNTIME_BUSINESS_ERROR`。
- **自动化单元回归（S2-TC01~TC03、S2-TC05）**：
  - `OpmCredentialToolTest` 验证 3 个独立 JVM 进程（含 `-Djava.security.egd=file:/dev/urandom`）签名一致、>117 字节 UTF-8 密钥多块 OAEP-SHA256 加密与单次 URL 解码后私钥还原、输出不含密钥原文。
  - `ApiHttpEngineTest` 与 `ApiConnectorContractResourceTest` 挂载 Logback `ListAppender` 覆盖登录 HTTP 500、登录网络中断、业务空体 401、业务失败（含 `errorStack`）和业务 HTTP 500，异常链、日志与连接测试诊断均零泄露。
- **未完成边界**：本记录仅代表本机源码与模拟验证；实施人员按配置说明实操走查、用友旧凭据作废回执、84.99 ARM64 正式构建/容器部署与真实用友测试账套验收仍待后续阶段执行。
