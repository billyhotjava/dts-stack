# F6/S2 部署 JupyterHub 海光多节点底座与双视图接入

[F6 交互式开发工作台与海光计算节点管理](../../README.md) · 运维与平台后端 · 4 个 Task · 7.5 人日 · `DRAFT`

**场景**　基于海光 x86_64 与 BW100 官方 DTK+PyTorch 基线构建离线镜像，搭建 JupyterHub 调度底座对接 3 台训练节点（K3s + 海光 DCU Device Plugin，保留纯 Docker 兜底配置）及全闪分布式共享存储，通过 Traefik `/jupyter` 同源路由复用平台登录态免登，支持 `/lab`（JupyterLab 4）与 `/tree`（Notebook 7）双视图及 WebSocket 稳定通信。

**验收**　新镜像登记到 `imgversion.conf` 并可离线加载；通过平台登录态免登直达 JupyterLab 4 与 Notebook 7；用户申请 1 卡/多卡 BW100 时容器内仅可见所分配卡号且 `torch.cuda.is_available()` 校验通过；闲置超时后会话自动回收释放卡资源。

**前置**　S1/T01 契约、硬件厂商交付的 BW100 DTK+PyTorch 离线镜像与设备插件、全闪存储挂载路径、ADR-09、ADR-10。参见 [F6 总览](../../README.md) 和 [Sprint 共同约定](../../../../README.md#共同约定)。

## 子任务

| 任务与产出 | 牵头 | 输入或前置 | 人日 | 状态 |
|---|---|---|---:|---|
| [T01 封装海光CPU与BW100离线镜像](T01-封装海光CPU与BW100离线镜像.md) | 运维与平台开发 | BW100 DTK 基础镜像、`imgversion.conf` | 2 | DRAFT |
| [T02 搭建多节点调度与共享存储挂载](T02-搭建多节点调度与共享存储挂载.md) | 运维与后端 | T01、S1/T01、全闪存储客户端 | 2.5 | DRAFT |
| [T03 打通Traefik同源免登与WebSocket代理](T03-打通Traefik同源免登与WebSocket代理.md) | 平台后端 | T02、`traefik-dynamic.yml`、`ForwardAuthResource` | 1.5 | DRAFT |
| [T04 验证多卡透传与双视图连通性](T04-验证多卡透传与双视图连通性.md) | 测试 | T01～T03 | 1.5 | DRAFT |

本页 T 编号均指当前 Story。按 [C14](../../../../it/README.md#c14) 核对场景，关联实测版本、异常路径和未关闭缺陷后单独给出验收结论。
