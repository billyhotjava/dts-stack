# T04：配置 Keycloak 口令策略与防爆破保护

- **唯一标识**：`V225-F1/S0/T04`（溯源原 `sprint-109/F1/S6/T06–T07`）
- **原事项 / Jira**：`PG-061` / [S10DC-307](https://jira.yuzhicloud.com/browse/S10DC-307)；`PG-062` / [S10DC-308](https://jira.yuzhicloud.com/browse/S10DC-308)
- **协议条款**：`2.3.2.10-1`（PDF p.10，GAP-23）
- **波次 / `STAGE1_DONE（基线 origin/v2.2.5 @ 83ef41ca3，阶段 1 源码与本机单测已完成；阶段 2–4 待执行）`

## 1. 协议要求与源码现状

- **源码缺陷**：`services/dts-keycloak/realm-dts.json` 缺失 `passwordPolicy`，且 L40–49 为 `bruteForceProtected=false`、`failureFactor=30`；`bin/lib/dts-keycloak-realm.sh` 仅在 Realm 不存在时导入。

## 2. 极简实现方案

1. 更新 `services/dts-keycloak/realm-dts.json`：增加可调默认 `passwordPolicy`（默认 `length(10) and upperCase(1) and lowerCase(1) and digits(1) and specialChars(1) and passwordHistory(5) and notUsername`）与 `bruteForceProtected=true`、`failureFactor=5`、`waitIncrementSeconds=900`、`maxFailureWaitSeconds=1800`。
2. 增强 `bin/lib/dts-keycloak-realm.sh`：对已存在 Realm 幂等更新上述策略参数（支持环境变量覆写），并同步兼容初始化口令不触发策略拦截。
3. 管理端极简配合（`dts-admin` + `dts-admin-webapp`）：提供读取当前 Realm 安全策略状态和解锁被锁用户的最小接口；在 `ops-config.tsx` `SECURITY` Tab 展示当前策略只读摘要，在 `user-management.tsx` 显示锁定徽标与「解锁」按钮（不重做复杂多级审批安全配置平台）。

## 3. Feature 级统一验证口径（原则三）

- 随 Feature 收口统一验证：JSON/脚本静态校验、管理端接口单测与构建通过；真实弱口令拦截与登录失败锁定留证在 `84.99` 部署后执行。

## 2026-12-02 二轮复核差距与整改方案（基线 4f6238c41）

> **复核结论**：P0 复开（**GAP-23**，`2.3.2.10-1`）。配置与页面已初步落地，但后端与脚本的合规校验存在“假合规”漏洞，存在绕过基线及回读失败误判风险。

### 1. 已核实根因（`4f6238c41`）

1. **子串匹配误判与项漏检**：`KeycloakAdminRestClient.java:1485-1508` 仅校验 `contains("length(")` 等子串而未解析括号内数值阈值（如 `length(1)` 仍判合规），且遗漏 `passwordHistory(>=5)`、`waitIncrementSeconds(>=900)`、`maxFailureWaitSeconds(>=1800)`、`maxDeltaTimeSeconds(>=43200)`、`permanentLockout(false)`；脚本 `bin/dts-keycloak-apply-security-policy.sh:439,485` 存在同款子串匹配缺陷。
2. **回读失败误报合规**：`KeycloakAdminRestClient.java:1705-1709` 在 `PUT` 更新后若回读 Realm 为空，直接回退使用本地请求体 `realmRepresentation`，导致 `KeycloakApiResource.java:3873-3885` 与前端 `ops-config.tsx:160-167` 误报 `compliant=true`。

### 2. 极简整改方案（原则一 + 原则二）

1. **正则数值阈值解析**：在 `KeycloakAdminRestClient` 中通过正则解析 `passwordPolicy` 各项数值（含 `length>=10`、大小写/数字/特殊字符 `>=1`、`passwordHistory>=5`、`notUsername`），并全量校验防爆破 4 项核心字段（`waitIncrementSeconds>=900`、`maxFailureWaitSeconds>=1800`、`maxDeltaTimeSeconds>=43200`、`permanentLockout=false`，叠加 `bruteForceProtected=true` 与 `failureFactor<=5`）。
2. **Fail-Closed 回读策略**：移除 `KeycloakAdminRestClient.java:1705-1709` 的本地请求体回退逻辑；当回读为空或异常时强制返回 `readbackVerified=false, compliant=false`，由 `KeycloakApiResource` 与 `ops-config.tsx` 如实展示未验证/不合规状态（纯状态拉取，无额外依赖）。
3. **脚本同源对齐**：同步收紧 `bin/dts-keycloak-apply-security-policy.sh:439,485` 的正则数值与防爆破全字段校验逻辑，消除前后端与部署脚本口径漂移。

### 3. Feature 级统一验证口径（原则三）

- 随 Feature 收口统一执行：单测覆盖 `length(1)` / 缺 `passwordHistory(5)` / 任一防爆破参数不达标均判定 `compliant=false`；模拟 `PUT` 后回读为空返回 `readbackVerified=false, compliant=false`；脚本静态校验与远程部署后真实弱口令/防爆破锁定留证全部通过。
