# F9/S1：采集引擎最小改动

归属：[F9 用友 ERP 接入](../../README.md) · 状态：**DRAFT** · 优先级：P0

---

## 1. 范围

OPM 首期走现有“登录换令牌”加默认请求头的配置（[F9 §1](../../README.md#1-背景与首期目标)）。引擎只补两处现有配置做不到的地方：放行内网地址、在登录地址中引用托管密钥。全量快照替换只在用友不能提供主键、`ts`、`dr` 时实施。

| Task | 内容 | 对应问题 | 状态 |
|---|---|---|---|
| [T01](T01-服务端放行内网ERP地址.md) | 新增服务端配置 `private-targets`，按“主机或网段:端口”放行内网地址 | H01 | DRAFT |
| [T02](T02-登录地址引用托管密钥.md) | `jwtLogin` 的登录地址支持 `{{secrets.x}}` 占位符，加密后的应用密钥保存为托管密钥 | H11 | DRAFT |
| [T03](T03-API全量快照替换.md) | **视用友答复**：`landing.writeMode=replace_snapshot`，独占目标表，同一事务里先删后插 | H08 | DRAFT（视 F9 §6 第 7 项） |

不在本 Story：

- OPM 签名实现，见 [F9 §9](../../README.md#9-第二阶段备选opm-签名实现)。
- 业务成功码判断、资源级只读标记、请求体分页。
- `bodyTemplate` 序列化（H06）、`recordPath` 必填（H07）、令牌缓存键（H10），这三项建议单独修，见 [F9 §3](../../README.md#3-现有引擎问题清单)。

---

## 2. 测试

本机执行。ARM64 整栈验证见 S4。

```bash
mvn -f source/pom.xml -pl dts-ingestion -am test -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtest="ApiHttpEngineTest,ApiHttpSourceConnectorTest"
# 只在实施 T03 时运行：PostgreSQL 集成测试，按 Sprint109 已核实的独立测试库条件
mvn -f source/pom.xml -pl dts-ingestion -am verify
```

| 用例 | 场景 | 通过标准 |
|---|---|---|
| **S1-TC01** | 内网地址未列入 `private-targets`；回环、链路本地、组播地址 | 拒绝，错误码 `API_RUNTIME_BLOCKED_URL`。回环等地址即使列入名单也拒绝 |
| **S1-TC02** | 列入名单的“主机:端口”和“网段:端口”；同一主机换端口；域名解析出多个地址，其中一个不在名单 | 前者放行，后两者拒绝。取令牌、业务请求、连接测试三条路径结果一致 |
| **S1-TC03** | 明文 HTTP：连接未打开 `allowHttp`；已打开 | 前者拒绝；后者在名单内时放行 |
| **S1-TC04** | 登录地址含 `{{secrets.password}}`，托管密钥值为 URL 编码后的密文 | 实际发出的令牌请求中，`client_secret` 为该密钥值，且只编码一次 |
| **S1-TC05** | 登录地址引用了未保存的密钥名 | 不发请求，报鉴权配置错误，错误信息只含占位符名称 |
| **S1-TC06** | 令牌请求返回 500 或网络中断 | 错误信息和日志中不含登录地址的 URL 参数和密钥值 |
| **S1-TC07** | 登录地址不含占位符的现有 `jwtLogin` 连接 | 行为与改动前一致 |
| **S1-TC08～TC10** | 只在实施 T03 时执行，见 [T03](T03-API全量快照替换.md#4-测试与完成标准) | — |

---

## 3. 完成标准

- [ ] 修改前对 `ApiHttpEngine.resolveTarget`、`loginForJwtToken` 做 GitNexus `impact` 分析，记录调用方和风险。
- [ ] S1-TC01～TC07 本机通过并留证；现有 API 相关测试与改动前同基线比较，没有新增失败。
- [ ] T03 是否实施按 F9 §6 第 7 项的答复登记；实施时 S1-TC08～TC10 在测试 PostgreSQL 实际运行并通过。
