# F9/S1/T01：服务端放行内网 ERP 地址

归属：[F9](../../README.md) / [S1](README.md) · 类型：后端（`dts-ingestion`） · 状态：**DRAFT** · 对应问题：H01

## 1. 做什么

1. **新增配置项**：`ApiProperties` 加 `privateTargets`（`List<String>`）。
   - 配置键为 `dts.ingestion.api.private-targets`，环境变量为 `DTS_INGESTION_API_PRIVATE_TARGETS`，多项用逗号分隔。
   - 每项格式为 `主机:端口` 或 `网段:端口`，例如 `erp-test.example.local:8080`、`10.20.30.0/24:8080`。端口必填。
   - 默认为空，即保持现在的行为。
   - 配置写在部署目录 Compose 的环境变量里，由正式交付包下发，不写死在代码或镜像中。
2. **修改检查逻辑**：`ApiHttpEngine.resolveTarget`（1480-1497 行）对每个解析出的地址做判断：
   - 是公网单播：放行（同现状）。
   - 是私网地址，并且“地址:端口”命中名单（主机名项先解析后比对）：放行。
   - 回环、链路本地、未指定、组播地址：始终拒绝，名单也放不开。
   - 其他：拒绝，错误码不变，为 `API_RUNTIME_BLOCKED_URL`。
   - 多地址时逐个检查，任一不符即拒绝；实际连接只用已检查过的地址（沿用现有的固定解析结果）。
3. **适用范围**：`resolveTarget` 已被业务请求、令牌请求（`executeRawPinned`）和连接测试共用，确认三处都经过它，不另开通道。
4. **名单不能从别处改**：页面、任务配置、连接配置的 `requestPolicy.allowedHosts` 都不能放宽这个名单。`allowedHosts` 只能进一步收窄，保持现状。
5. **明文 HTTP**：沿用连接上已有的 `allowHttp` 开关（`ConnectionProfileFormModal.tsx:449`、`ApiHttpEngine.java:1463`），本任务不改；放开时按 F9 ADR-F9-04 留审批记录。

## 2. 不做

- 按连接 ID 或环境绑定名单（各环境连接 ID 不同，维护成本高）。
- 连接测试超时、大小等参数的配置化。

## 3. 测试与完成标准

- `ApiHttpEngineTest`：用模拟的 `HostAddressResolver` 覆盖 S1-TC01～TC03。
  - 名单项：主机名、IPv4 网段、端口不符、多地址中混有不在名单的地址、回环地址列入名单。
  - 分别经业务请求、令牌请求、连接测试三条路径验证。
- `ApiPropertiesTest`（或现有配置测试）：格式错误的名单项（缺端口、非法网段）在启动校验时报错，不静默忽略。
- 运行态：84.99 正式镜像的采集容器中，用 `private-targets` 放行用友测试地址后，实际完成 DNS、TCP 和取令牌，记录在 S4/T02。只有本机结果时，现场网络标为待验证。
