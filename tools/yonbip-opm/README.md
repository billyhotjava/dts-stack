# 用友 YonBIP/NCC OPM 离线凭据工具与配置说明

本目录随 DTS 正式交付包下发至 `<部署目录>/tools/yonbip-opm/`，用于离线计算用友 OPM 开放平台（`client_credentials` + L0）所需的固定签名与加密密钥。

## 文件清单

- `OpmCredential.java`：纯 JDK 21 单文件源码（零外部依赖、不联网、不落盘）。
- `OpmCredential.jar`：由正式交付打包流程预编译生成的可执行 JAR，适用于仅安装 JRE 21（无 `jdk.compiler`）的现场环境。
- `opm-connection-config-guide.html`：离线单文件配置手册，可直接使用浏览器（含麒麟 Chrome 95）打开。
- `check_dts_ingestion_env.sh`：现场只读自检。检查运行中的 dts-ingestion 镜像是否带 API 修复与诊断日志，列出 HTTP API 数据源的脱敏配置，并把 `event=api_*` 诊断日志全量导出为 `<报告名>-api-events.log`。
- `diagnose_erp_opm.sh` + `erp-diagnose.env.example`：绕开 DTS、按 DTS 的请求方式直接调用用友登录和业务接口，输出脱敏诊断报告和判定码。参数模板复制为 `erp-diagnose.env`（`chmod 600`）后填写，填好的文件不要外传或提交。

## 运行方式

先将用友提供的 **单行纯 Base64 X.509 公钥** 保存为临时文件（不含 `-----BEGIN PUBLIC KEY-----` 头尾与折行，用完立即删除）：

```bash
# 方式一：仅安装 JRE 21（正式交付包推荐）
java -jar tools/yonbip-opm/OpmCredential.jar \
  --biz-center <账套编码> \
  --client-id <应用编码> \
  --public-key-file /tmp/erp-pub.txt

# 方式二：安装完整 JDK 21
java tools/yonbip-opm/OpmCredential.java \
  --biz-center <账套编码> \
  --client-id <应用编码> \
  --public-key-file /tmp/erp-pub.txt
```

运行后按终端提示输入应用密钥（不回显，禁止通过命令行参数传入）。如需为非 `{}` 请求体签名，可附加 `--body '<请求体原文>'`。

输出中的“业务请求体指纹”是请求体原文 SHA-256 的前 8 位。dts-ingestion 每次业务调用的日志都带 `req_body_sha8`（实际发送的请求体指纹）和 `sig_source`（签名来自 `default_headers` 连接默认请求头、`resource_headers` 资源请求头，或 `opm_body_signature` 托管签名）。两边指纹不一致，说明签名对应的请求体和实际发送的不是同一份，需要按实际请求体重新计算签名。
