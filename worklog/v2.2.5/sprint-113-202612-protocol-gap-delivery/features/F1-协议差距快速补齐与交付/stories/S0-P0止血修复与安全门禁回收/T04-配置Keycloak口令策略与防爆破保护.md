# T04：配置 Keycloak 口令策略与防爆破保护

- **唯一标识**：`V225-F1/S0/T04`（溯源原 `sprint-109/F1/S6/T06–T07`）
- **原事项 / Jira**：`PG-061` / [S10DC-307](https://jira.yuzhicloud.com/browse/S10DC-307)；`PG-062` / [S10DC-308](https://jira.yuzhicloud.com/browse/S10DC-308)
- **协议条款**：`2.3.2.10-1`（PDF p.10，GAP-23）
- **波次 / 状态**：Wave 0 / DRAFT（关联 **D-06**）

## 1. 协议要求与源码现状

- **源码缺陷**：`services/dts-keycloak/realm-dts.json` 缺失 `passwordPolicy`，且 L40–49 为 `bruteForceProtected=false`、`failureFactor=30`；`bin/lib/dts-keycloak-realm.sh` 仅在 Realm 不存在时导入。

## 2. 极简实现方案

1. 更新 `services/dts-keycloak/realm-dts.json`：增加可调默认 `passwordPolicy`（默认 `length(10) and upperCase(1) and lowerCase(1) and digits(1) and specialChars(1) and passwordHistory(5) and notUsername`）与 `bruteForceProtected=true`、`failureFactor=5`、`waitIncrementSeconds=900`、`maxFailureWaitSeconds=1800`。
2. 增强 `bin/lib/dts-keycloak-realm.sh`：对已存在 Realm 幂等更新上述策略参数（支持环境变量覆写），并同步兼容初始化口令不触发策略拦截。
3. 管理端极简配合（`dts-admin` + `dts-admin-webapp`）：提供读取当前 Realm 安全策略状态和解锁被锁用户的最小接口；在 `ops-config.tsx` `SECURITY` Tab 展示当前策略只读摘要，在 `user-management.tsx` 显示锁定徽标与「解锁」按钮（不重做复杂多级审批安全配置平台）。

## 3. Feature 级统一验证口径（原则三）

- 随 Feature 收口统一验证：JSON/脚本静态校验、管理端接口单测与构建通过；真实弱口令拦截与登录失败锁定留证在 `84.99` 部署后执行。
