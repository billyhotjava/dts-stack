# DTS 数据管理平台 v2.2.5 集成接口规范与外部系统联调台账

- **对应协议事项**：`PG-092`（数据标准与交换口径）、`PG-095`（集成接口说明）、`PG-107`（ERP 用友 OPM）、`PG-108`（PLM）、`PG-109`（QMIS）、`PG-110`（线下多格式业务数据）、`PG-111`（一体化平台人员/组织主数据）、`PG-112`（第三方应用对外数据交换）、`PG-136`（多系统单点登录 SSO）、`PG-066`（PKI/CA 与 USBKey 真机登录）
- **交付状态**：**接口规范、网关源码与离线契约校验步骤已交付；真实外部系统联调须在甲方提供测试账套/接口环境/真机 USBKey 后执行并签字归档。**

---

## 1. 对外开放数据服务接口规范（`dts-dataservice`，`PG-046～049, PG-095, PG-112`）

### 1.1 统一鉴权与安全管道（`OpenApiAccessFilter.java`）

所有 `/openapi/**` 请求（`/openapi/mdm/v1/ping` 连通性探针除外）均强制经过 4 级顺序拦截与审计记录：
1. **Token 校验（HTTP 401）**：校验请求头 `Authorization: Bearer <token>`，通过 SHA-256 哈希在 `AccessCache` 中匹配有效且未过期的外部应用令牌。
2. **来源 IP 白名单校验（HTTP 403）**：通过 `IpAddressUtils.resolveClientIp` 解析真实源 IP，校验是否在应用允许 IP/CIDR 白名单内。
3. **API 授权与写权限校验（HTTP 403）**：校验应用是否已获授目标接口编码（如 `mdm.depts`、`metadata.assets`、`dict.codes`、`data.<code>`）；调用 `/write` 受控写入时，须同时满足应用级 `allow_write=true` 与平台级 `svc_api` 写白名单策略。
4. **应用级限流与密级上限（HTTP 429 / 403）**：按应用配置执行 `AppRateLimiter` 频控，并将应用 `maxLevel`（最高可访问数据密级）透传至 `dts-platform` 执行行/表级密级截断；全量调用结果写入集中审计日志。

### 1.2 开放接口端点清单

| 类别 | 方法与路径 | 接口代码（Grant） | 输出格式（`?format=` 或 `Accept`） | 源码位置 |
|---|---|---|---|---|
| 连通性探针 | `GET /openapi/mdm/v1/ping` | 无需令牌 | `JSON` | `OpenMdmResource.java` |
| 组织主数据查询 | `GET /openapi/mdm/v1/depts?status=&orgCode=` | `mdm.depts` | `JSON`（附 `X-Data-As-Of` 快照时间戳） | `OpenMdmResource.java` |
| 人员主数据查询 | `GET /openapi/mdm/v1/users?status=&orgCode=` | `mdm.users` | `JSON`（附 `X-Data-As-Of` 快照时间戳） | `OpenMdmResource.java` |
| 已发布数据 API 单次查询 | `POST /openapi/data/v1/{code}` | `data.{code}` | `JSON` / `XML` / `CSV` | `OpenDataResource.java` |
| 已发布数据 API 批量查询 | `POST /openapi/data/v1/{code}/batch` | `data.{code}` | `JSON` / `XML` / `CSV` | `OpenDataResource.java` |
| 受控数据更新（默认关闭） | `POST /openapi/data/v1/{code}/write` | `data.{code}` + `allowWrite=true` | `JSON`（支持 `row` / `rows` 与 `mode`） | `OpenDataResource.java` |
| 资产元数据查询 | `GET /openapi/metadata/v1/assets?keyword=&domain=&dept=&maxLevel=&page=&size=` | `metadata.assets` | `JSON` / `XML` / `CSV` | `OpenMetadataResource.java` |
| 字段元数据查询 | `GET /openapi/metadata/v1/assets/{id}/columns?maxLevel=` | `metadata.columns` | `JSON` / `XML` / `CSV` | `OpenMetadataResource.java` |
| 数据字典目录查询 | `GET /openapi/dict/v1/codes?keyword=` | `dict.codes` | `JSON` / `XML` / `CSV` | `OpenDictResource.java` |
| 数据字典码项查询 | `GET /openapi/dict/v1/codes/{code}/items?includeDisabled=` | `dict.items` | `JSON` / `XML` / `CSV` | `OpenDictResource.java` |

### 1.3 JSON / XML / CSV 三格式协商规范（`OpenApiFormat.java`、`SimpleXml.java`、`SimpleCsv.java`）

- 优先级：查询参数 `?format=json|xml|csv` 优先于 HTTP 请求头 `Accept`（`application/json`、`application/xml`、`text/csv`）。
- 字符集与转义：统一采用 `UTF-8`；CSV 遵循 RFC 4180 双引号转义与中文表头兼容；XML 输出良构根元素并对特殊字符（`& < > " '`）完整转义；空值明确表达不截断列位。

---

## 2. 上游系统接入与主数据/认证集成接口

### 2.1 一体化平台主数据接收网关（`dts-admin`，`PG-111`）

- **源码位置**：`source/dts-admin/src/main/java/com/yuzhi/dts/admin/web/rest/MdmGatewayResource.java`、`MdmGatewayService.java`、`OpenMdmExportResource.java`
- **参考规范**：[docs/intergration/mdm/DTS主数据接口接入指南.md](../intergration/mdm/DTS主数据接口接入指南.md)、[docs/intergration/mdm/现场同步失败排障指南.md](../intergration/mdm/现场同步失败排障指南.md)
- **关键契约**：支持部门（`orgCode`、`parentCode`、`deptName`、`status`）与人员（`userCode`、`deptCode`、`securityLevel`）增量/全量同步，自动落库并同步至 Keycloak `dept_code` 属性与 `dts-dataservice` 本地主数据快照表。

### 2.2 用友 ERP（YonBIP OPM）采集连接器（`PG-107`）

- **源码位置**：`YonbipOpmCredentialService.java`、`YonbipOpmCredentialResource.java`、`AddaxJobService.java`、`source/dts-ingestion/src/test/resources/fixtures/yonbip-opm-budget-exec-sanitized.json`
- **关键契约**：支持应用凭证加密存储、AccessToken 自动刷新、分页拉取及按业务主键 + `ts` 时间戳 + `dr` 逻辑删除标记执行增量/全量入湖至受管 ODS（`ods_finance_*`、`ods_proc_*`）。

### 2.3 多系统 SSO 与 PKI/USBKey 认证集成（`PG-136 / PG-066`）

- **多系统 SSO**：基于 `dts-keycloak`（Keycloak 26.3.4，`services/dts-keycloak/realm-dts.json`，Realm=`S10`），标准支持 **OIDC 1.0 / OAuth 2.0 / SAML 2.0**，Token Claim 透传 `dept_code`、`roles`、`personnel_level`，支持统一登出（Backchannel/Frontchannel Logout）。
- **PKI/CA 与 USBKey**：
  - 源码位置：`PkiChallengeService.java`、`PkiVerificationService.java`、`PkiAuthProperties.java`
  - 详细协议说明：[docs/intergration/pki/pki-auth.md](../intergration/pki/pki-auth.md)、[docs/intergration/pki/pki-crypto-modes.md](../intergration/pki/pki-crypto-modes.md)
  - 认证链路：前端向平台请求随机挑战码 → USBKey 客户端生成 PKCS#7（CMS SignedData）签名 → 提交 `originDataB64 + signDataB64 + certContentB64 + signType` → `dts-admin` 按 `signType`（普密 `RSA/PM` 或商密 `SM2`）路由至厂商验签网关/SDK JAR 校验通过后签发平台会话。

---

## 3. 外部业务系统真机联调台账（`V225-F1/S12/T02`）

| 联调编号 | 对应 PG | 目标外部系统 | 平台侧底座就绪状态 | 联调前甲方必须提供的外部前置条件 | 现场实机联调验收证据（待采集） | 当前联调状态 |
|---|---|---|---|---|---|---|
| `INT-01` | `PG-107` | 用友 ERP（YonBIP OPM） | 凭证管理、Token 刷新、模拟联调与预算/采购 ODS 模板已就绪 | 真实测试账套 URL、AppKey/AppSecret、接口白名单、主键/`ts`/`dr` 字段确认单 | 真实账套拉取日志、ODS 行数与预算/采购金额逐笔对账签字单 | **待甲方提供真实账套联调** |
| `INT-02` | `PG-108` | PLM 系统 | 通用 JDBC（达梦/Oracle/MySQL/SQLServer）与 HTTP 采集连接器已就绪 | PLM 只读库账号或 REST 接口文档、网络策略放通、字段字典 | 连接测试截图、采集入 ODS 行数及核心项目/型号字段对账单 | **待甲方提供 PLM 环境联调** |
| `INT-03` | `PG-109` | QMIS 质量系统 | 质量不合格品/质量目标 dbt 模型与 Excel/数据库双通道已就绪 | QMIS 直连接口/只读视图权限，或书面确认阶段性采用受控模板导入（走 `PG-142`） | QMIS 直连采集记录与对账单，或双方签署的阶段口径确认单 | **待甲方明确接口或签署口径** |
| `INT-04` | `PG-110` | 线下业务数据（Excel/CSV/JSON/Log） | `S2/T01–T02` 已补齐 JSON/日志解析，`S3` 已补齐自定义填报 | 现场脱敏/真实业务样本文件（覆盖财务、质量、采购、设备、专利） | 四类格式上传解析截图、错误行定位演示、入 ODS 对账单 | **工程就绪，待现场真实样本验收** |
| `INT-05` | `PG-111` | 一体化平台（人员/组织） | `dts-admin` MDM 接收网关与 `dts-dataservice` 出口已就绪 | 一体化平台推送测试环境或拉取接口凭证、组织树编码映射表 | 增量/全量同步日志、部门树与人员 `dept_code` 一致性对账单 | **待甲方提供一体化平台联调** |
| `INT-06` | `PG-112` | 第三方应用数据交换 | `dts-dataservice` 四类开放接口（MDM/数据/元数据/字典）及三格式已就绪 | 选定至少 1 家真实第三方消费系统、分配 IP 白名单与密级上限 | 真实调用成功/越权拒绝/超频限流审计截图与消费方确认签字 | **待甲方指定第三方应用联调** |
| `INT-07` | `PG-136` | 多系统单点登录（SSO） | Keycloak `S10` Realm OIDC/SAML 底座已就绪 | 甲方参与 SSO 集成的目标业务系统清单、回调地址与账号映射规则 | 跨系统免重复登录、权限映射及统一登出录屏与测试报告 | **待甲方提供对接系统联调** |
| `INT-08` | `PG-066` | PKI/CA 与 USBKey | `/pki-session` 完整挑战-验签-会话链路已实现 | 甲方真机 USBKey、CA 根/中间证书、厂商验签网关或 SDK JAR | 正常插 Key 登录、拔 Key、过期/吊销证书拒绝及退出留证 | **待甲方提供真机 USBKey 联调** |

---

## 4. 离线契约自检步骤（现场联调前必跑）

在尚未接入甲方真实外部系统前，研发与实施团队可通过以下仓库离线测试与契约检查提前锁定平台侧接口零回归：

```bash
# 1. dts-dataservice 开放接口、鉴权、CSV/XML 序列化与受控写入契约测试
mvn -f source/dts-dataservice/pom.xml test \
  -Dtest=OpenApiAccessFilterTest,OpenDataResourceTest,OpenMetadataAndDictResourceTest,SimpleCsvXmlTest,OpenMdmConsumerContractTest

# 2. dts-admin MDM 接收网关与导出契约测试
mvn -f source/dts-admin/pom.xml test \
  -Dtest=MdmGatewayServicePartialValidationTest,OpenMdmExportServiceTest,OpenMdmExportResourceTest

# 3. dts-platform 用友 OPM 凭证服务单测
mvn -f source/dts-platform/pom.xml test \
  -Dtest=YonbipOpmCredentialServiceTest,YonbipOpmCredentialResourceTest
```
