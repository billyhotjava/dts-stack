# DTS 主数据接口接入指南（第三方应用系统）

| 项目 | 内容 |
| --- | --- |
| 文档版本 | V1.0（草案） |
| 适用对象 | 需要从 DTS 获取组织、部门、用户数据的第三方应用系统 |
| 字段依据 | 院《主数据接口文档（正式版）》表 3 IT 组织（2022 规范）、表 4 用户（2022 规范） |
| 编写日期 | 2026-11-16 |

## 1 概述

DTS 向第三方应用系统提供以下两类主数据接口：

| 序号 | 接口 | 方法 | 地址 | 说明 |
| --- | --- | --- | --- | --- |
| 1 | 组织和部门全量数据 | GET | `/openapi/mdm/v1/depts` | 按条件返回组织、部门数据 |
| 2 | 用户全量数据 | GET | `/openapi/mdm/v1/users` | 按条件返回用户数据 |
| 3 | 连通性检查 | GET | `/openapi/mdm/v1/ping` | 不需要令牌，只用于检查网络是否连通 |

说明：

- 返回字段名称、类型、取值与院主数据接口规范保持一致。已对接院主数据平台的系统，可以直接沿用原有的字段解析逻辑。
- DTS 的组织、人员数据主要来自院主数据平台的定期同步，同时包含本单位在 DTS 中补充维护的部门和人员。
- 接口只提供查询，不提供新增、修改、删除。

## 2 接入流程

1. **提交申请**：第三方系统填写附录 A《接口接入申请表》，提交给 DTS 管理员。
2. **开通权限**：DTS 管理员审核后，为该系统开通所需接口，配置调用方服务器 IP 白名单，发放访问令牌（Token）并告知有效期。
3. **联调测试**：在测试环境完成联调，确认字段解析、同步逻辑正确。
4. **正式上线**：DTS 管理员开通正式环境权限，第三方系统切换到正式地址。

令牌到期前，DTS 管理员会重新发放；令牌泄露或系统下线时，请及时通知 DTS 管理员作废。

## 3 通用约定

### 3.1 接口地址

```
{DTS接口地址}/openapi/mdm/v1/{接口路径}
```

`{DTS接口地址}` 在开通时由 DTS 管理员提供，测试环境和正式环境地址不同。

### 3.2 基本要求

| 项目 | 约定 |
| --- | --- |
| 传输协议 | HTTPS（必须）。本环境使用单位自签 CA 证书，须先导入根证书 `ca.crt` 才能调用，详见 3.6。禁止使用 HTTP，禁止关闭证书校验 |
| 字符编码 | UTF-8 |
| 返回格式 | JSON |
| 时间格式 | `yyyy-MM-dd HH:mm:ss`，北京时间 |
| 访问来源 | 只接受申请时登记的服务器 IP 调用 |

### 3.3 身份认证

除连通性检查 `/ping` 外，每次调用都必须在请求头中携带访问令牌：

```
Authorization: Bearer {访问令牌}
```

要求：

- 令牌只能保存在第三方系统的服务端（配置文件或密钥管理系统），**不得写在前端页面、浏览器或移动端程序中**，不得写入日志。
- 一个令牌只给一个系统使用，不得转给其他系统。

### 3.4 返回结构

所有接口统一返回以下结构：

```json
{
  "status": 200,
  "code": null,
  "message": "OK",
  "data": [ ]
}
```

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| status | Integer | 200 表示成功；-1 表示失败 |
| code | String | 失败时的错误码，见第 6 节；成功时为 null |
| message | String | 结果说明 |
| data | Array | 成功时为数据集合；失败时为 null |

### 3.5 调用频率

默认不限制调用频率。如果某个系统的调用影响了服务，DTS 管理员可以单独为该系统设置每秒调用上限，并提前通知对方。

全量接口建议**每天同步 1～2 次**，在第三方系统本地保存一份，不要在每次业务操作时实时调用。

### 3.6 HTTPS 调用与根证书导入

本环境接口只通过 HTTPS 提供，使用单位自签发的 CA 证书。第三方系统必须导入根证书后才能建立可信连接；请按本节配置，不要改用 HTTP，也不要关闭证书校验。

**为什么必须 HTTPS**

- 访问令牌是长期凭证，返回内容包含人员、组织等敏感主数据，HTTP 明文传输会被链路嗅探截获。
- 即使网关把 HTTP 重定向到 HTTPS，第一跳 HTTP 请求仍会明文携带令牌，等同泄露；必须直接用 `https://` 地址发起调用。
- 关闭证书校验（如 `curl -k`、`verify=False`、信任所有证书）会使 HTTPS 失去防中间人能力，同样禁止。

**根证书从哪里来**

- 根证书文件为 `ca.crt`（PEM 格式，证书主题 `CN=DTS Local CA`），由 DTS 管理员在开通时随接口地址一并提供。
- 该证书在 DTS 部署目录的 `services/certs/ca.crt` 生成；第三方无需自行生成，向管理员索取即可。
- 接口地址的域名必须在该证书的 SAN（`*.基础域名`）范围内；若地址域名与证书不符，即使导入根证书也会校验失败，请联系管理员核对。

**导入与调用方法**

curl（用 `--cacert` 指定根证书，接口地址以 `https://` 开头）：

```bash
curl --cacert ca.crt \
  "{DTS接口地址}/openapi/mdm/v1/depts?status=1&orgCode=9012" \
  -H "Authorization: Bearer {访问令牌}"
```

Java（先把 `ca.crt` 导入 PKCS12 信任库，再按第 8 节加载为 SSLContext）：

```bash
keytool -importcert -trustcacerts -noprompt -alias dts-ca \
  -file ca.crt -keystore dts-truststore.p12 -storetype PKCS12 -storepass changeit
```

Python（requests 用 `verify` 指向根证书）：

```python
import requests
resp = requests.get(
    "{DTS接口地址}/openapi/mdm/v1/users",
    headers={"Authorization": "Bearer " + token},
    params={"status": 1, "orgCode": "9012"},
    verify="ca.crt",
    timeout=60,
)
```

**证书有效期与轮换**

- 服务器证书有效期约 2 年、根证书约 10 年；到期前 DTS 管理员会换发并通知，若换发了新的根证书，第三方需重新导入 `ca.crt`。
- 证书校验失败时应告警并联系管理员，不要通过关闭校验来绕过。

## 4 组织和部门全量数据接口

根据查询条件返回组织和部门数据。

- 地址：`/openapi/mdm/v1/depts`
- 方法：GET

### 4.1 请求参数

| 参数 | 参数名称 | 参数类型 | 是否必填 | 参数说明 | 示例 |
| --- | --- | --- | --- | --- | --- |
| status | 可用性 | Integer | 否 | 1：可用；0：不可用。不提供则返回所有状态的数据 | 1 |
| orgCode | 组织编码 | String | 否 | 不提供则返回全院数据；仅字母、数字、`-`、`_`，长度不超过 64 | 9012 |

### 4.2 返回字段

`data` 为组织/部门集合，每条记录字段如下：

| 序号 | 属性名称 | 属性名 | 类型 | 说明 |
| --- | --- | --- | --- | --- |
| 1 | 一体化平台的 id | diepId | String | 本版本暂不提供，固定返回空字符串，后续版本补充 |
| 2 | 类型 | type | String | 固定为"部门"。DTS 不区分组织和部门，组织也按部门返回 |
| 3 | 部门名称 | deptName | String | |
| 4 | 部门简称 | shortName | String | |
| 5 | 部门代码 | deptCode | String | **唯一标识**，第三方系统应以此字段关联部门 |
| 6 | 上级部门代码 | parentCode | String | 顶级节点为空 |
| 7 | 启用标识 | status | String | 停用：0；启用：1。来自院方主数据的部门按院方原值输出；DTS 本地新建的部门为 1（DTS 不停用部门，删除的部门不再出现在结果中） |
| 8 | 排序号 | sort | String | |
| 9 | 组织编码 | orgCode | String | |
| 10 | 创建时间 | createTime | String | 该记录在 DTS 中的创建时间，yyyy-MM-dd HH:mm:ss |
| 11 | 修改时间 | changeTime | String | 该记录在 DTS 中的最后修改时间，yyyy-MM-dd HH:mm:ss |

### 4.3 调用示例

请求：

```bash
curl --cacert ca.crt -X GET "{DTS接口地址}/openapi/mdm/v1/depts?status=1&orgCode=9012" \
  -H "Authorization: Bearer {访问令牌}"
```

返回：

```json
{
  "status": 200,
  "code": null,
  "message": "OK",
  "data": [
    {
      "diepId": "",
      "type": "部门",
      "deptName": "示例研究所",
      "shortName": "示例所",
      "deptCode": "9012",
      "parentCode": "",
      "status": "1",
      "sort": "1",
      "orgCode": "9012",
      "createTime": "2025-11-17 10:00:00",
      "changeTime": "2026-11-01 09:30:00"
    },
    {
      "diepId": "",
      "type": "部门",
      "deptName": "示例一部",
      "shortName": "一部",
      "deptCode": "901201",
      "parentCode": "9012",
      "status": "1",
      "sort": "10",
      "orgCode": "9012",
      "createTime": "2025-11-17 10:00:00",
      "changeTime": "2026-11-01 09:30:00"
    }
  ]
}
```

## 5 用户全量数据接口

根据查询条件返回用户数据。

- 地址：`/openapi/mdm/v1/users`
- 方法：GET

### 5.1 请求参数

| 参数 | 参数名称 | 参数类型 | 是否必填 | 参数说明 | 示例 |
| --- | --- | --- | --- | --- | --- |
| status | 可用性 | Integer | 否 | 1：可用；0：不可用。不提供则返回所有状态的数据 | 1 |
| orgCode | 组织编码 | String | 否 | 不提供则返回全院数据；仅字母、数字、`-`、`_`，长度不超过 64 | 9012 |

### 5.2 返回字段

`data` 为用户集合，每条记录字段如下：

| 序号 | 属性名称 | 属性名 | 类型 | 说明 |
| --- | --- | --- | --- | --- |
| 1 | 一体化平台的 id | diepId | String | 本单位在 DTS 中补充维护的人员，此字段为空 |
| 2 | 用户账号 | userCode | String | **唯一标识**，第三方系统应以此字段关联用户 |
| 3 | 用户名称 | userName | String | |
| 4 | 用户是否可用 | status | Integer | 停用：0；启用：1。表示该人员在主数据中的状态，与其能否登录 DTS 无关 |
| 5 | 用户排序 | sort | String | |
| 6 | 身份证 | identityCard | String | **本接口不提供身份证号**，固定返回空字符串。保留该字段只为与院主数据规范的字段结构保持一致 |
| 7 | 密级 | securityLevel | String | 一般 0、重要 1、核心 2 |
| 8 | 所属编组 | orgCode | String | |
| 9 | 所属部门 | deptCode | String | 对应组织和部门接口中的 deptCode |
| 10 | 创建时间 | createTime | String | 该记录在 DTS 中的创建时间，yyyy-MM-dd HH:mm:ss |
| 11 | 修改时间 | updateTime | String | 该记录在 DTS 中的最后修改时间，yyyy-MM-dd HH:mm:ss |
| 12 | 兼职账号 | partnerCodes | String | 多个账号以英文逗号分隔；没有时为空 |

### 5.3 调用示例

请求：

```bash
curl --cacert ca.crt -X GET "{DTS接口地址}/openapi/mdm/v1/users?status=1&orgCode=9012" \
  -H "Authorization: Bearer {访问令牌}"
```

返回：

```json
{
  "status": 200,
  "code": null,
  "message": "OK",
  "data": [
    {
      "diepId": "9a3E1001",
      "userCode": "zhangsan",
      "userName": "张三",
      "status": 1,
      "sort": "1",
      "identityCard": "",
      "securityLevel": "0",
      "orgCode": "9012",
      "deptCode": "901201",
      "createTime": "2025-11-17 10:00:00",
      "updateTime": "2026-11-01 09:30:00",
      "partnerCodes": ""
    }
  ]
}
```

## 6 错误码

| HTTP 状态码 | code | 说明 | 处理建议 |
| --- | --- | --- | --- |
| 400 | PARAM_INVALID | 请求参数不正确 | 检查参数名称和取值 |
| 401 | TOKEN_INVALID | 未携带令牌、令牌错误或已过期 | 检查请求头；过期的联系 DTS 管理员重新发放 |
| 403 | IP_NOT_ALLOWED | 调用方 IP 不在白名单内 | 联系 DTS 管理员登记服务器 IP |
| 403 | API_NOT_AUTHORIZED | 该令牌未开通此接口 | 联系 DTS 管理员开通 |
| 429 | RATE_LIMITED | 超过为该系统单独设置的调用上限（默认不限制，未单独设置时不会出现） | 降低调用频率，稍后重试 |
| 500 | INTERNAL_ERROR | DTS 内部错误 | 稍后重试；持续失败请联系 DTS 管理员，并提供调用时间 |
| 503 | SERVICE_UNAVAILABLE | 服务暂不可用（如维护中） | 稍后重试 |

说明：

- 第三方系统应**以 HTTP 状态码判断结果**。IP 白名单、限流、服务维护等情况可能由 DTS 网关直接拦截，此时响应内容不一定是 JSON，也不一定带 `code`。
- 遇到 502、504 等上表未列出的状态码，按 503 处理。

失败返回示例：

```json
{
  "status": -1,
  "code": "TOKEN_INVALID",
  "message": "无效令牌或令牌已过期",
  "data": null
}
```

## 7 对接建议

1. **以代码作为唯一标识**：部门以 `deptCode`、用户以 `userCode` 关联，不要用 `diepId` 或名称关联。`diepId` 可能为空，名称也可能变化。
2. **停用不等于删除**：`status=0` 表示停用，记录仍会返回。第三方系统应据此停用本地账号或部门，不要直接物理删除。
3. **全量比对更新**：每次拉取全量数据后，按唯一标识与本地数据比对，分别处理新增、变更、停用。上次存在、本次不再返回的记录，建议先标记，人工确认后再处理。
4. **按组织分批拉取**：数据量较大时，可以按 `orgCode` 分别调用。
5. **失败重试**：遇到 429、500、503 时，间隔 1 分钟以上再重试，连续失败 3 次后停止并告警，不要循环快速重试。
6. **敏感数据保护**：返回数据包含人员信息，第三方系统应按本系统的安全要求保存和使用，不得转给其他系统。

## 8 Java 调用示例

下例先按 3.6 将 `ca.crt` 导入信任库 `dts-truststore.p12`，再加载为 SSLContext 发起 HTTPS 调用。

```java
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

public class DtsMdmClient {

    public static void main(String[] args) throws Exception {
        String baseUrl = "{DTS接口地址}"; // 以 https:// 开头
        String token = System.getenv("DTS_MDM_TOKEN"); // 令牌从配置读取，不要写在代码里

        // 加载仅含 DTS 根证书(ca.crt)的信任库，见 3.6
        KeyStore ts = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(Path.of("dts-truststore.p12"))) {
            ts.load(in, "changeit".toCharArray());
        }
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(ts);
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null, tmf.getTrustManagers(), null);

        HttpClient client = HttpClient.newBuilder()
            .sslContext(ssl)
            .connectTimeout(Duration.ofSeconds(10))
            .build();

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(baseUrl + "/openapi/mdm/v1/users?status=1&orgCode=9012"))
            .header("Authorization", "Bearer " + token)
            .timeout(Duration.ofSeconds(60))
            .GET()
            .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        System.out.println("HTTP " + response.statusCode());
        System.out.println(response.body());
    }
}
```

## 附录 A 接口接入申请表

| 项目 | 填写内容 |
| --- | --- |
| 系统名称 | |
| 建设/运维单位 | |
| 系统负责人及电话 | |
| 技术联系人及电话 | |
| 调用方服务器 IP（可多个） | |
| 申请接口 | □ 组织和部门全量数据　□ 用户全量数据 |
| 数据范围（orgCode） | □ 全院　□ 指定组织：＿＿＿＿ |
| 预计调用频率 | 每天＿＿次 |
| 用途说明 | |
| 申请日期 | |

## 附录 B 修订记录

| 版本 | 日期 | 修订内容 |
| --- | --- | --- |
| V1.0（草案） | 2026-11-16 | 首次编写：组织和部门、用户两个全量查询接口 |
| V1.0（草案）修订 2 | 2026-11-16 | 身份证号不提供（字段保留、固定为空）；调用频率默认不限制，可按系统单独设置上限；部门 type 固定为"部门" |
| V1.0（草案）修订 | 2026-11-16 | 部门 diepId 暂不提供；时间字段明确为 DTS 记录时间；用户状态明确为主数据状态；补充证书与网关错误说明；失败 status 统一为 -1 |
| V1.0（草案）修订 3 | 2026-11-17 | 补充 HTTPS 调用与根证书 ca.crt 导入方法（3.6）；明确禁止 HTTP 与关闭证书校验；curl/Java 示例加入根证书；/ping 免令牌；orgCode 字符集与长度约束 |
