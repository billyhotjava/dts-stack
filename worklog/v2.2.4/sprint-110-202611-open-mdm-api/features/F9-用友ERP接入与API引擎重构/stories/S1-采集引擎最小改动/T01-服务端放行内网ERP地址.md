# F9/S1/T01：服务端放行内网 ERP 地址

归属：[F9](../../README.md) / [S1](README.md) · 类型：后端（`dts-ingestion`） · 状态：**DRAFT** · 对应问题：H01

## 1. 做什么

1. **新增配置项**：`ApiProperties` 加 `privateTargets`（`List<String>`）。
   - 配置键为 `dts.ingestion.api.private-targets`，环境变量为 `DTS_INGESTION_API_PRIVATE_TARGETS`，多项用逗号分隔。
   - 每项格式为精确的 `主机:端口` 或 `IP:端口`，例如 `erp-test.example.local:8443`。IPv6 使用 `[地址]:端口`。不接受网段、通配项或缺少端口的配置。
   - 默认留空，内网服务可达范围由现场网络规则控制。填入条目后，内网服务还须匹配名单中的主机和端口。
   - 配置写在部署目录 Compose 的环境变量里，由正式交付包下发，不写死在代码或镜像中。
2. **修改检查逻辑**：`ApiHttpEngine.resolveTarget`（1480-1497 行）对每个解析出的地址做判断：
   - 是公网单播：放行（同现状）。
   - 内网请求须与托管连接基础地址同源，且解析结果全部属于支持的 RFC1918 IPv4、IPv6 ULA 或共享 IPv4 地址（`100.64.0.0/10`）。设置非空名单时，再按 URL 的主机或 IP 及端口精确匹配。
   - 回环、链路本地、未指定、组播地址及Tailscale 保留服务地址、已知云元数据地址始终拒绝。
   - 其他：拒绝，错误码不变，为 `API_RUNTIME_BLOCKED_URL`。
   - 多地址时逐个检查，任一不符即拒绝；实际连接只用已检查过的地址（沿用现有的固定解析结果）。
3. **适用范围**：`resolveTarget` 已被业务请求、令牌请求（`executeRawPinned`）和连接测试共用，确认三处都经过它，不另开通道。
4. **名单不能从别处改**：页面、任务配置、连接配置的 `requestPolicy.allowedHosts` 都不能放宽这个名单。`allowedHosts` 只能进一步收窄，保持现状。
5. **明文 HTTP**：私网明文 HTTP 必须由托管连接的 `requestPolicy.allowHttp=true` 明确开启，资源或任务不能覆盖。按 F9 ADR-F9-04 留存审批记录。

## 2. 不做

- 私网审批条目按部署实例配置，请求同时绑定当前托管连接的基础地址。
- 连接测试超时、大小等参数的配置化。

## 3. 测试与完成标准

- `ApiHttpEngineTest`：用模拟的 `HostAddressResolver` 覆盖 S1-TC01～TC03。
  - 默认模式下验证同源 RFC1918、ULA 和普通共享 IPv4 地址。名单模式下验证精确主机或 IP、不同主机解析到同一 IP、端口不符、跨来源、DNS 混合地址、回环和网段输入。
  - 分别经业务请求、令牌请求、连接测试三条路径验证。
- `ApiPropertiesTest`（或现有配置测试）：格式错误的名单项（缺端口、非法网段）在启动校验时报错，不静默忽略。
- 运行态：84.99 正式镜像的采集容器中，按现场网络规则和部署名单（如有），实际完成 DNS、TCP 和取令牌，记录在 S4/T02。只有本机结果时，现场网络标为待验证。
