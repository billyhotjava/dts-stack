# dts-dataservice 运维手册（G4）

## 基本信息

- 容器：`dts-dataservice`，端口 8084，只在 `dts-core` 网络内，不映射宿主机端口；**只运行一个实例**（见 `nfr-budget.md`）。
- 对外路由：`https://<HOST_API>/openapi/mdm/v1/{depts,users,ping}`；管理路由：`https://<HOST_PLATFORM_UI>/dataservice/api/**`（需登录，所级管理员：所级数据管理员、所级领导或运维管理员）。
- 数据库：`dts_dataservice`；日志：`/data/dts-stack/logs/dts-dataservice/` 和 `docker logs`。
- 依赖：只依赖 dts-pg 启动；admin 不可用时继续用最后一份快照，审计留在本地待发送表。

## 健康检查

```bash
docker exec <dataservice 容器> curl -s http://127.0.0.1:8084/management/health
```

`components.dataservice.details` 里：

| 字段 | 含义 |
|---|---|
| `snapshots.<dataset>.synced` | 是否同步成功过；`false` 时对外接口返回 503 |
| `snapshots.<dataset>.asOf` / `lastSuccessAt` / `lastError` | 快照时间、最近成功时间、最近失败原因 |
| `auditBacklog` | 等待送到 admin 的审计条数 |
| `auditRejected` | 被 admin 拒收、已停止重试的审计条数 |
| `warnings` | 快照 1 小时未更新、从未同步、积压超过 10 万时出现；此时状态为 WARN，HTTP 仍为 200 |

## 常见问题

| 现象 | 查什么 | 处理 |
|---|---|---|
| 对外接口返回 503 `SERVICE_UNAVAILABLE` | `snapshots.*.synced` 是否为 false；`lastError` | 首次部署在第一次同步前属正常（启动后约 15 秒）；否则看下一行 |
| 日志 `event=mdm_sync_failed reason=TRANSPORT_*` | admin 是否在运行 | admin 恢复后下一轮（5 分钟内）自动同步 |
| `reason=HTTP_401` | admin 与 dataservice 的 `DTS_DATASERVICE_TO_ADMIN_TOKEN` 是否一致；admin 是否在 .env 修改后重建过 | 改 .env 后重建 admin 和 dataservice |
| `reason=SERVICE_TOKEN_NOT_CONFIGURED` | dataservice 容器环境变量 | 补 .env 后重建 dataservice |
| `reason=ROW_COUNT_DROP:x/y` | admin 主数据是否被大量删除 | 新数据少于上一份 50% 时拒绝替换；确认是正常删除后，临时调低 `DTS_DATASERVICE_MDM_MIN_RETAIN_RATIO` 重建，同步后改回 |
| 接口返回空列表 | admin 部门是否有 `dept_code`；`admin_keycloak_user` 是否有人员 | admin 日志 `open-mdm.export.dept.skipped reason=DEPT_CODE_MISSING` 表示被跳过的行 |
| admin 日志 `open-mdm.export.user.security-level-unknown count=N` | 日志 `samples` 列出的人员和院方原值（最多 20 个） | 院方推送了 0/1/2 以外的密级，对外按 `"0"` 输出；请院方更正后重新推送 |
| 调用方 403 `IP_NOT_ALLOWED` | 待发送表或 admin 审计中的 `clientIp` | 白名单要填 Traefik 看到的来源地址；伪造 `X-Forwarded-For` 无效 |
| 作废令牌后还能调 | 是否部署了多个实例 | 单实例下立即生效；多实例不支持 |
| `auditBacklog` 持续增长 | admin 是否在运行；调用量是否持续超过每秒 20 次 | admin 恢复后自动补送；高频调用方设每秒上限 |
| 数据接口（`/openapi/data/v1/*`）返回 503，主数据正常 | dataservice 日志 `event=data_api_platform_unavailable cause=...` | `TRANSPORT_*`：platform 未运行；`HTTP_401/403`：两边 `DTS_DATASERVICE_TO_PLATFORM_TOKEN` 不一致或 platform 未重建；`SERVICE_TOKEN_NOT_CONFIGURED`：dataservice 未配置该键（Sprint110 F6） |
| 接口授权页提示“数据 API 目录暂不可用” | 同上，日志 `event=data_api_catalog_unavailable` | 恢复 platform 或凭据后刷新；已有授权可照常取消 |
| 数据接口 403 `LEVEL_NOT_ALLOWED` | 应用“最高密级”与接口密级 | 接口密级高于应用最高密级；调高应用最高密级或换接口 |
| 数据接口 409 `API_NOT_READY` | “数据 API 管理”中该接口是否绑定数据集、有返回字段 | 补齐后重新发布 |
| `auditRejected` 不为 0 | `select action, last_error, payload->>'actor' from ds_audit_outbox where stage = 'REJECTED'` | 多为操作人不是 DTS 用户（422）；查明后可删除这些行 |

## 日志事件

`mdm_sync_replaced` / `mdm_sync_unchanged`（同步成功）、`mdm_sync_failed`（同步失败及原因）、`audit_forward_retry`（admin 不可用，退避重试）、`audit_forward_rejected ... retry=stopped`（被拒，不再重试）、`audit_outbox_purged`（清理 7 天前已送达记录）、`open_api_access_lookup_failed` / `request_db_error`（数据库异常，接口返回 503）。

## 重启与停机

- 重启 dataservice 不丢快照和待发送审计（都在数据库）；内存中最多 10 秒的调用计数会丢。
- 停 admin 或 platform 不影响对外接口；停 platform 时管理页面不可用。
- 停 dts-pg 时 dataservice 接口返回 503。
