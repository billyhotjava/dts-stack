# F9/S1/T02：可插拔鉴权 SPI 与契约单一真源重构

归属：[F9](../../README.md) / [S1](README.md) · 类型：后端设计与开发（`dts-ingestion`、`dts-platform`） · 状态：**DRAFT**

## 1. 本期范围

1. 在既有鉴权注册与 HTTP 引擎上为 `yonbipOpm` 建立最小扩展接口。provider 描述声明字段名、类型、是否必填、敏感属性与允许的值。原有六种鉴权方式的配置读写、默认值及失败重试语义继续沿用，整套内建 provider 的迁移和通用 Token 参数配置按独立需求安排。
2. 引擎掌握实际传输。OPM 实现只构造认证参数、请求头、报文及解码结果，通过引擎提供的受限认证请求入口换令牌。引擎统一校验认证和业务目的地址、TLS、超时、重定向和字节上限。限制解码及解压后的响应大小，认证及业务请求共享本次执行的总时限。只向实现提供连接所需的已授权密钥，响应转换使用对应请求的认证状态。凭据和报文仅在运行时使用，记录诊断时过滤认证数据及 URL 查询参数。
3. Token 缓存按托管连接标识、环境、已批准的认证目的和配置或凭据版本隔离，部署时由平台明确版本变化来源。一次请求使用匹配的 Token 与解码状态，过期或明确的 Token 失效才允许获准只读资源刷新后重试一次。探活实际请求令牌，以验证当前凭据。版本变更前的缓存和并发中失效的旧记录均不得覆盖新版本。
4. `dts-platform` 的数据源写入、敏感字段校验、凭据版本元数据及前端表单消费同一份经过服务端注册的字段描述。落实 OPM 所需字段和现有 provider 的兼容，不让未知 provider 或未注册字段通过新增入口。沿用托管 `secrets`/`secretRefs` 加密保存。在同一 provider 内按字段更新，未提交字段保留；切换 provider 时服务端按新旧字段归属清理旧凭据与引用，定义显式撤销行为。保存、掩码、轮换版本与运行时读取结果分别可验证。

## 2. 影响范围

- `dts-ingestion` 的 `ApiHttpEngine`、`ApiAuthProviderRegistry`、`ApiConnectorContractResource` 与 OPM 协议适配。
- `dts-platform` 的 `ApiSecretMetadataService`、`ApiDataSourceSupport`、`InfraManagementService` 与托管凭据保存/读取链路。

## 3. 测试与完成标准

- **S1-TC04** 验证持久化和现有 provider 兼容。更新一个敏感字段后，以实际加密存储重新读取、查看版本摘要并再次探活，确认其他字段继续可用。覆盖 provider 切换、全部留空保存和现有鉴权模式。
- **S1-TC05** 验证 OPM 当前版本换令牌、明确失效只刷新一次、两连接同业务标识但凭据不同互不共享缓存。使用本地受控服务验证认证与业务请求受同一网络策略管理，覆盖越界拒绝、解码后超限、请求总时限和认证信息的脱敏。
- 后端定向测试入口为 `mvn -f source/pom.xml -pl dts-ingestion,dts-platform -am test -Dtest=ApiAuthProviderRegistryTest,ApiHttpEngineTest,ApiConnectorContractResourceTest,ApiSecretMetadataServiceTest,InfraManagementServiceTest,InfraDataSourceResourceTest -Dsurefire.failIfNoSpecifiedTests=false`。
