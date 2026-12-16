# F6/S2/T03 打通Traefik同源免登与WebSocket代理

[部署 JupyterHub 海光多节点底座与双视图接入](README.md) · 平台后端 · 1.5 人日 · `IN_PROGRESS`

**输入**　T02 JupyterHub 服务、`services/dts-proxy/dynamic/traefik-dynamic.yml`、`docker-compose-app.yml`、`NotebookForwardAuthResource.java`。遵循 [Sprint 共同约定](../../../../README.md#共同约定)。

**工作内容**
1. 按 [F6 安全与权限边界](../../README.md#3-本期安全与权限边界adr-10) 确认允许的用户、浏览器源和工作台承载方式。同源方案在 `docker-compose-app.yml` 配置按需启用的 `dts-jupyterhub` 服务和平台域名下的 `/jupyter` 路由。隔离域方案在评审后确定 SSO 路由和页面承载方式。
2. 网关复用可信的 DTS 身份，按 F6/S3/T01 确认的开发权限放行工作台。浏览器提供的内部身份头在网关清除，Hub 仅接受可信入口的身份。用户服务器路由、文件接口和 WebSocket 握手均校验服务器归属。
3. 调度管理接口和令牌限定到平台受信内网服务。规格受 T02 清单与配额约束。联调 WebSocket 升级和超时，验证正常内核运行。
4. 运维记录路由启用、鉴权边界和停用回退步骤。按 Sprint M3 G3/G4 记录部署与验收。

**完成条件**　有开发权限的用户免登访问双视图，未登录触发登录或返回 401，已登录但无开发权限及跨用户请求被拒绝。按批准的嵌入或新窗口方案验证两种视图，内核 WebSocket 连续运行 30 分钟不断连。

**验证记录**　2026-12-15　已为工作台配置独立的转发鉴权，验证账号、角色、运行会话和 WebSocket 请求路径。Compose 路由解析通过。待验证实际浏览器免登、角色变更、跨账号拒绝与 WebSocket 连续运行 30 分钟。 现场结果登记到 [C14](../../../../it/README.md#c14)。
