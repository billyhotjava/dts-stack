# F9/S1：采集引擎最小改动

归属：[F9 用友 ERP 接入](../../README.md) · 状态：**IN_PROGRESS** · 优先级：P0

---

## 1. 范围

OPM 首期走现有“登录换令牌”加默认请求头的配置（[F9 §1](../../README.md#1-背景与首期目标)）。首期补齐精确私网目的准入、登录地址引用托管密钥与缓存隔离，以及单资源全量快照的校验和发布。

| Task | 内容 | 对应问题 | 状态 |
|---|---|---|---|
| [T01](T01-服务端放行内网ERP地址.md) | 默认按现场网络规则访问同源内网地址，支持用 `private-targets` 限定精确主机和端口 | H01 | DRAFT |
| [T02](T02-登录地址引用托管密钥.md) | `jwtLogin` 查询参数支持托管密钥占位符，令牌按连接和登录凭据隔离 | H10、H11 | DRAFT |
| [T03](T03-API全量快照替换.md) | `landing.writeMode=replace_snapshot`，校验业务成功及总数后事务替换专用表 | H04、H08 | DRAFT |

不在本 Story：

- OPM 签名实现，见 [F9 §9](../../README.md#9-第二阶段备选opm-签名实现)。
- 资源级只读标记、请求体分页。
- 任意 `bodyTemplate` 序列化（H06）和通用 `recordPath` 校验规则（H07），见 [F9 §3](../../README.md#3-现有引擎问题清单)。

---

## 2. 测试

本机执行。ARM64 整栈验证见 S4。

```bash
mvn -f source/pom.xml -pl dts-ingestion -am test -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtest="ApiHttpEngineTest,ApiHttpSourceConnectorTest"
# PostgreSQL 集成测试，使用独立测试库
mvn -f source/pom.xml -pl dts-ingestion -am verify
```

| 用例 | 场景 | 通过标准 |
|---|---|---|
| **S1-TC01** | 已配置非空 `private-targets`，目标不在名单内；回环、链路本地、组播地址 | 拒绝，错误码 `API_RUNTIME_BLOCKED_URL`。回环等地址即使列入名单也拒绝 |
| **S1-TC02** | 空名单与已配置名单下的同源 RFC1918、ULA 或共享地址；更换端口、跨源、公私网混合 DNS | 空名单允许符合地址条件的同源目标，非空名单还须匹配精确主机和端口。跨源私网和混合 DNS 均拒绝。取令牌、业务请求、连接测试三条路径结果一致 |
| **S1-TC03** | 明文 HTTP：连接未打开 `allowHttp`；已打开 | 前者拒绝；后者按同源和当前地址策略处理 |
| **S1-TC04** | 登录地址含 `{{secrets.password}}`，托管密钥值为 URL 编码后的密文 | 实际发出的令牌请求中，`client_secret` 为该密钥值，且只编码一次 |
| **S1-TC05** | 登录地址引用了未保存的密钥名 | 不发请求，报鉴权配置错误，错误信息只含占位符名称 |
| **S1-TC06** | 令牌请求返回 500 或网络中断 | 错误信息和日志中不含登录地址的 URL 参数和密钥值 |
| **S1-TC07** | 登录地址不含占位符的现有 `jwtLogin` 连接 | 行为与改动前一致 |
| **S1-TC08～TC10** | 见 [T03](T03-API全量快照替换.md#3-验证与完成标准) | — |

---

## 3. 完成标准

- [x] 修改前对 `ApiHttpEngine.resolveTarget`、`loginForJwtToken`、`executePage`、`invalidateJwtToken`、`ApiRawLandingService.snapshotScope`、`ApiSourceConfigNormalizer` 做 GitNexus `impact` 分析，记录调用方和风险（均为 LOW）。
- [x] S1-TC01～TC07 本机通过并留证；现有 API 相关测试与改动前同基线比较，没有新增失败。
- [x] S1-TC08～TC10 在测试 PostgreSQL 实际运行并通过。

## 4. 本机验证记录（2026-11-25）

- 基线提交 `575351570`（含 `8797708a3`）+ 本机补齐测试，JDK 21.0.13 下 `dts-ingestion` 96 项单元/PG 落库测试 + `ApiOpmExampleJsonIT` 4 项集成测试、`dts-platform` 46 项测试全部通过。
- 已覆盖：精确 `private-targets`（拒绝网段/通配/缺端口/跨源/同 IP 别名/环回/混合 DNS/私网 HTTPS 禁校验）经业务、取令牌、连接测试三路径；`loginUrl` 完整查询值占位符替换、缓存隔离、表单媒体类型、保存时明文 `client_secret` 拦截；`replace_snapshot` 校验（拒绝增量/回补/分页/多资源/重定向/缺策略/未知旧数据）与取消/异常回滚。
- 84.99 ARM64 正式构建、部署与用友实网验证留待 S4/T02。
