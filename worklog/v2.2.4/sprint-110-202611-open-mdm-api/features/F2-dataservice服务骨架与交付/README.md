# F2：dts-dataservice 服务骨架与交付

**优先级**：P0
**状态**：IN_PROGRESS（T01 完成；T02 的现场升级缺口见 assets/release-plan.md）

## 目标

新增可独立构建、独立部署、独立启动的 `dts-dataservice`：只依赖 `dts-pg` 中自己的库 `dts_dataservice`，进入正式交付包和升级流程，可以单独回滚。

## 契约定义

| 类型 | 契约 | 关键字段/签名 |
|---|---|---|
| 工程 | `source/dts-dataservice`（Maven 模块，Spring Boot，Java 版本与其他服务一致） | 只依赖 `dts-common` 纯工具；不依赖 admin/platform 的任何模块 |
| 数据库 | `dts_dataservice`，账号 `dts_dataservice` | 只授权本库；表由 Liquibase 管理 |
| 健康检查 | `GET /management/health` | 只检查本库；快照为空**不影响**健康状态，单独报 `snapshot` 指标 |
| 配置 | `PG_DB/PG_USER/PG_PWD_DATASERVICE`、`DTS_ADMIN_BASE_URL`（默认 `http://dts-admin:8081`）、`DTS_DATASERVICE_TO_ADMIN_TOKEN`（审计也发往同一个 admin 地址） | 令牌只来自环境变量或密钥文件，不写进镜像（D6） |
| Compose | 服务 `dts-dataservice` | `depends_on` 只有 `dts-pg`；`mem_limit` 768m；`restart: unless-stopped` |
| Traefik | 对外：`Host(${HOST_API}) && PathPrefix(/openapi/mdm)`<br>管理：`Host(${HOST_PLATFORM_UI}) && PathPrefix(/dataservice/api)` | 对外路由**不挂** `platform-forward-auth`。管理路由按顺序挂两个中间件：先清除客户端自带的 `X-DTS-*` 请求头，再挂 `platform-forward-auth`（ADR-10） |

## Task 列表

| ID | Task | 优先级 | 状态 | 依赖 |
|---|---|---|---|---|
| [T01](T01-服务骨架与独立数据库.md) | 服务骨架与独立数据库 | P0 | READY | - |
| [T02](T02-镜像编排路由与升级.md) | 镜像、编排、路由与升级流程 | P0 | READY | T01 |

## Definition of Ready

- [x] 契约已钉死
- [x] 竖切片已画通
- [x] UI 落点：无
- [x] 依赖：Q6 已确认
- [x] 验收可验证

## 完成标准

- [ ] 单独构建、单独启动；admin、platform 都停止时，dataservice 仍能启动并报告健康。
- [ ] 新装和升级两种路径都能创建库和账号；回滚时只撤下 dataservice，不影响其他服务。
