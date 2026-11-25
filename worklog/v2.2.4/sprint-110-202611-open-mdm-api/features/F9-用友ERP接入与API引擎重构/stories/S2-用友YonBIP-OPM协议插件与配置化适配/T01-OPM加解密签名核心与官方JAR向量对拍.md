# F9/S2/T01：OPM 加解密签名核心与官方 JAR 向量对拍

归属：[F9](../../README.md) / [S2](README.md) · 类型：后端开发（`dts-ingestion`） · 状态：**DRAFT**

---

## 1. 目标与实现内容

在 `com.yuzhi.dts.ingestion.service.etl.api.auth.yonbip` 包中基于 JDK 21 标准库纯净实现 `YonbipOpmCrypto` 工具类（零 FastJSON、零 commons-codec 外部新增依赖），严格对齐反编译核实的 `APICurUtils` 密码学行为并修复官方 SDK 编码隐患：

1. **RSA-OAEP-SHA256 分块公钥加密**：
   - 算法：`RSA/ECB/OAEPWithSHA-256AndMGF1Padding`，显式构造 `OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT)`；
   - 分块大小默认 117 字节，显式 UTF-8 编码输出标准 Base64。
2. **OPM 签名算法（`SHA1PRNG` 确定性盐 + SHA-256）**：
   - `SecureRandom.getInstance("SHA1PRNG")` + `setSeed(pubKey.getBytes(StandardCharsets.UTF_8))` 生成 16 字节盐 → Base64 去除 `\r|\n` → 拼接在原文后 → UTF-8 字节做 SHA-256 输出小写 64 位十六进制；
   - 注：显式检查 JDK 21 运行环境（Linux x86_64 与远程鲲鹏 ARM64）下 `SUN` 提供者的 `SHA1PRNG` 行为一致性，避免跨平台偏差。
3. **对称加解密与 GZIP（支持 `L0`～`L4` 安全等级）**：
   - `L0`：明文直通；
   - `L1`：AES/CTR/NoPadding（密钥为 `Base64.decode(securityKey)`，IV 为 `securityKey.substring(0, 16).getBytes(UTF-8)`）；
   - `L2`：GZIP 压缩/解压 + Base64；
   - `L3`：请求先压缩再加密，响应先解密再解压；
   - `L4`：请求先加密再压缩，响应先解压再解密。

---

## 2. 影响范围

- `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/api/auth/yonbip/YonbipOpmCrypto.java`
- `source/dts-ingestion/src/test/java/com/yuzhi/dts/ingestion/service/etl/api/auth/yonbip/YonbipOpmCryptoParityTest.java`

---

## 3. 测试方法与验证标准

- 对应 **S2-TC01、S2-TC02、S2-TC03**：
  1. 在 `YonbipOpmCryptoParityTest` 中使用独立测试类加载器（或按协议复现的测试向量）直接调用 `OpenAPIUtil-1.0.0.jar` 的 `SHA256Util.getSHA256`、`Encryption`、`Decryption`、`CompressUtil`（注意仅在 test scope 使用，不修改生产 `pom.xml`），逐项比对输出；
  2. 对 `example.json` 全文（141KB 含中文）执行 `L0`～`L4` 往返加解密解压测试；
  3. 验证非法 `secretLevel`、截断密钥、损坏密文抛出带清晰错误码的 `ApiHttpException`（无 GBK 乱码）。
- **执行命令**：
  ```bash
  mvn -f source/pom.xml -pl dts-ingestion test -Dtest="YonbipOpmCryptoParityTest"
  ```
- **完成标准**：全部对拍用例 100% 字节级通过；ARM64 构建阶段同测试套件在鲲鹏 JDK 21 下复跑通过。
