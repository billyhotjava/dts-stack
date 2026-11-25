# F9/S2/T01：OPM 离线凭据工具

归属：[F9](../../README.md) / [S2](README.md) · 类型：运维工具（纯 JDK） · 状态：**DRAFT**

## 1. 为什么需要

OPM 的令牌签名、业务签名、加密后的应用密钥都是固定值（[核对记录 §4](../../assets/opm-sdk-check/README.md#4-对-f9-方案的结论)）。运维只需在拿到用友凭据时算一次，用友更换密钥时再算一次，因此不需要在采集服务里写签名代码，也不需要引入用友 SDK。

## 2. 做什么

工具位于 `tools/yonbip-opm/OpmCredential.java`，只依赖 JDK 21。在仓库根目录运行 `java tools/yonbip-opm/OpmCredential.java --biz-center <账套> --client-id <应用> --public-key-file <公钥文件>`，然后按提示输入应用密钥。非交互调用使用受控标准输入。公钥文件为 X.509 Base64 文本。

**输入**

| 参数 | 来源 | 传入方式 |
|---|---|---|
| `--biz-center` | 账套编码 | 命令行参数 |
| `--client-id` | 应用编码 | 命令行参数 |
| `--public-key-file` | 用友公钥（Base64 文本） | 文件路径 |
| `--body` | 业务请求体，默认 `{}` | 命令行参数 |
| 应用密钥 | 用友单独交付 | **从不回显的控制台提示或标准输入读取**。不作为命令行参数传入 |

**算法**（与 SDK 一致，依据 [核对记录 §2](../../assets/opm-sdk-check/README.md#2-反编译确认的协议)）

- **签名** `sign(str)`：
  1. `SecureRandom.getInstance("SHA1PRNG", "SUN")`，先用公钥的 UTF-8 字节 `setSeed`，再取 16 字节盐。
  2. 盐做 Base64 编码。
  3. 对 `str + 盐` 的 UTF-8 字节做 SHA-256，输出小写十六进制。
- **令牌签名**：`sign(clientId + 应用密钥 + 公钥)`。
- **业务签名**：`sign(clientId + 请求体 + 公钥)`。
- **加密密钥**：
  1. 算法为 `RSA/ECB/OAEPWithSHA-256AndMGF1Padding`，必须显式传入 `new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT)`。
  2. 明文按 117 字节切块分别加密，拼接后用 Base64 编码。
  3. 最后做一次 URL 编码。

**输出**（打印到标准输出，按连接表单的填写顺序排列）

1. **登录地址**：
   ```
   /nccloud/opm/accesstoken?grant_type=client_credentials&client_id=<应用编码>&biz_center=<账套编码>&client_secret={{secrets.password}}&signature=<令牌签名>
   ```
2. **登录密码**：URL 编码后的加密密钥，填进连接的密码框，按托管密钥保存。
3. **默认请求头 JSON**：
   ```json
   {
     "client_id": "<应用编码>",
     "signature": "<业务签名>",
     "repeat_check": "Y",
     "ucg_flag": "y",
     "Content-Type": "application/json;charset=utf-8"
   }
   ```
4. 业务签名覆盖传入的请求体原文。接入任务配置的请求体应使用相同内容。工具不再次打印请求体。

登录密码为可重复使用的身份材料。直接录入托管密码框，禁止录屏、写入普通配置或归档输出。工具默认输出不含 `Idempotency-Key`。只有在用友确认只读查询可安全重放且固定值不会跨周期或查询复用结果后，才添加 `Idempotency-Key: dts-readonly-query`。

加密每次都会得到不同的结果（OAEP 自带随机数），但服务端都能解开。两个签名每次相同。

## 3. 不做

- 不保存任何输入或输出文件。输出由运维直接复制到连接表单。
- 不做 L1～L4 加密，不做 password、refresh_token 两种取令牌方式。
- 不进入采集服务，也不进入任何生产依赖。

## 4. 待核对

- 是否随正式交付包下发（放在部署目录的工具目录下），在 S4/T02 定。
- 现场如果只有采集容器里的 JRE，需要确认该 JRE 是否包含 `jdk.compiler` 模块。单文件源码运行依赖这个模块；没有时改为先编译成 class 再交付。

## 5. 测试与完成标准

- 测试放在 `assets/opm-sdk-check/` 下，与 SDK 做比对（S2-TC01～TC03）：
  - 合成 2048 位密钥对。
  - 应用密钥原文分别为 30 字节和 167 字节（后者拆为 2 块）。
  - 请求体分别为 `{}` 和含中文的 JSON。
  - 比对两个签名，并用私钥解密加密密钥。
- 用 `strace` 或进程列表检查，应用密钥不出现在命令行参数中。
- 完成标准：比对全部一致，结果写入 [核对记录](../../assets/opm-sdk-check/README.md)；工具用法写入 T02 的配置说明。
