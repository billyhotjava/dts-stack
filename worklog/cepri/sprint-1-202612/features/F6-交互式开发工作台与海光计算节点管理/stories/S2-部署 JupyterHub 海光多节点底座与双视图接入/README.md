# F6/S2 部署 JupyterHub 海光多节点底座与双视图接入

[F6 交互式开发工作台与海光计算节点管理](../../README.md) · 运维与平台后端 · 4 个 Task · 8.5 人日 · `IN_PROGRESS`

**2026-12-15 进展**　已验证 Hub 配置、模拟调度和专用鉴权。待正式离线交付及网络、共享盘、内核联调。 4 项任务均在进行中，详见各任务验证记录和 [F6 接入条件](../../README.md)。[C14](../../../../it/README.md#c14) 尚未完成。

**场景**　基于海光 x86_64 与 BW100 官方 DTK+PyTorch 构建离线镜像。现场没有 K8s，JupyterHub 用自定义 Docker Spawner 经 mTLS 连接 3 台海光训练节点（及现场另行提供的 CPU 服务器）的 Docker Engine，卡位由平台分配，使用全闪共享存储。授权用户经平台登录进入 `/lab` 或 `/tree`，按 G1 确认的接入方式验证 WebSocket。

**验收**　三套镜像符合架构矩阵与 `imgversion.conf`，可离线加载。通过 C14 的免登和权限拒绝用例，验证 CPU 会话占零卡，BW100 单卡及多卡会话仅使用获分配的卡，未经平台分配的启动被拒，空闲超时后释放资源。

**前置**　S1/T01 契约、硬件厂商交付的 BW100 DTK+PyTorch 离线镜像、各节点 Docker Engine 与 mTLS 证书、全闪存储挂载路径、ADR-09、ADR-10。参见 [F6 总览](../../README.md) 和 [Sprint 共同约定](../../../../README.md#共同约定)。

## 子任务

| 任务与产出 | 牵头 | 输入或前置 | 人日 | 状态 |
|---|---|---|---:|---|
| [T01 封装海光CPU与BW100离线镜像](T01-封装海光CPU与BW100离线镜像.md) | 运维与平台开发 | BW100 DTK 基础镜像、`imgversion.conf` | 2 | IN_PROGRESS |
| [T02 搭建多节点调度与共享存储挂载](T02-搭建多节点调度与共享存储挂载.md) | 运维与后端 | T01、S1/T01、各节点 Docker 接入、全闪存储客户端 | 3.5 | IN_PROGRESS |
| [T03 打通Traefik同源免登与WebSocket代理](T03-打通Traefik同源免登与WebSocket代理.md) | 平台后端 | T02、`docker-compose-app.yml`、`NotebookForwardAuthResource` | 1.5 | IN_PROGRESS |
| [T04 验证多卡透传与双视图连通性](T04-验证多卡透传与双视图连通性.md) | 测试 | T01～T03 | 1.5 | IN_PROGRESS |

本页 T 编号均指当前 Story。按 [C14](../../../../it/README.md#c14) 核对场景，关联实测版本、异常路径和未关闭缺陷后单独给出验收结论。
