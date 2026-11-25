# F9/S2/T01：OPM 签名对拍与 RSA-OAEP 互验

归属：[F9](../../README.md) / [S2](README.md) · 类型：后端开发（`dts-ingestion`） · 状态：**DRAFT**

---

## 1. 目标与实现内容

在 `com.yuzhi.dts.ingestion.service.etl.api.auth.yonbip` 包中使用 JDK 21 标准库实现 `YonbipOpmCrypto`，覆盖首期 `client_credentials` 换令牌及 L0 业务请求需要的协议操作。

1. **RSA-OAEP-SHA256 分块公钥加密**：
   - 算法：`RSA/ECB/OAEPWithSHA-256AndMGF1Padding`，显式构造 `OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT)`；
   - 以样件的 2048 位公钥和 SDK 的 117 字节切分方式为首期联调基线，显式使用 UTF-8，输出标准 Base64。公钥规格由用友按目标环境确认，发出请求前检查模长及 OAEP 可承载的单块上限。
   - 本机复核 SDK `Decryption.priDecrypt` 固定按 128 字节拆密文，2048 位密钥的单块密文为 256 字节。1024 位密钥的 OAEP-SHA256 单块明文上限为 62 字节，SDK 会将较长明文按 117 字节处理。使用独立 JDK 私钥实现按实际模长拆块，分别验证 SDK 和 DTS 两条加密路径的原文还原。
2. **OPM 签名算法（`SHA1PRNG` 确定性盐 + SHA-256）**：
   - `SecureRandom.getInstance("SHA1PRNG")` + `setSeed(pubKey.getBytes(StandardCharsets.UTF_8))` 生成 16 字节盐 → Base64 去除 `\r|\n` → 拼接在原文后 → UTF-8 字节做 SHA-256 输出小写 64 位十六进制；
   - 本机使用 ASCII 公钥和含中文的 UTF-8 报文对拍。鲲鹏整栈验收以同一组样例在正式镜像中完成请求和响应核对。
3. **L0 报文**
   - 签名时使用实际发出的 UTF-8 JSON，传输交由 S1 的 HTTPS 客户端处理。后续安全等级待用友交付相应的请求、响应和错误报文后补充独立验收。

---

## 2. 影响范围

- `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/api/auth/yonbip/YonbipOpmCrypto.java`
- `source/dts-ingestion/src/test/java/com/yuzhi/dts/ingestion/service/etl/api/auth/yonbip/YonbipOpmCryptoParityTest.java`

---

## 3. 测试方法与验证标准

- 对应 **S2-TC01、S2-TC02、S2-TC03**
  1. 在 `YonbipOpmCryptoParityTest` 中以 SDK `SHA256Util.getSHA256` 结果为签名对照，使用临时生成的测试密钥。SDK 与其依赖只在本机测试调用。
  2. 用测试向量验证短串、117 字节边界及多块 RSA-OAEP。加密密文允许随随机填充变化，以独立私钥实现复核全部块的解密原文及 Query 单次 URL 编码。
  3. 用含中文的脱敏或合成 JSON 验证 L0 传输，并验证不支持的安全等级和无法解析的公钥在发起请求前失败，错误信息使用统一的脱敏路径。
- **执行命令**：
  ```bash
  mvn -f source/pom.xml -pl dts-ingestion test -Dtest="YonbipOpmCryptoParityTest"
  ```
- **完成标准**：本机签名向量匹配、RSA 明文还原、L0 报文核对通过。正式鲲鹏整栈验证用同一协议在真实测试端验签取令牌和查询，归档脱敏证据。
