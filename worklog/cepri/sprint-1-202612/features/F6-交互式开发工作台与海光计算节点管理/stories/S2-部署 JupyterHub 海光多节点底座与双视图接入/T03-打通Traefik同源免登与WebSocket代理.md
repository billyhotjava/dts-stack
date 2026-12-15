# F6/S2/T03 打通Traefik同源免登与WebSocket代理

[部署 JupyterHub 海光多节点底座与双视图接入](README.md) · 平台后端 · 1.5 人日 · `DRAFT`

**输入**　T02 JupyterHub 服务、`services/dts-proxy/dynamic/traefik-dynamic.yml`、`docker-compose-app.yml`、`ForwardAuthResource.java`。遵循 [Sprint 共同约定](../../../../README.md#共同约定)。

**工作内容**　
1. 在 `docker-compose-app.yml` 增加 `dts-jupyterhub` 服务（按 profile 或开关启用）及 Traefik 路由规则：匹配同源子路径 `PathPrefix(\`/jupyter\`)`，挂载既有 `platform-forward-auth@file` 与 `security-headers@file` 中间件，确保与平台门户同域以规避第三方 Cookie 拦截。
2. 在 JupyterHub 端配置 `base_url = '/jupyter'` 及自定义 Header Authenticator：信任 Traefik 转发的 `X-DTS-User` / `X-DTS-Display-Name`（并清理浏览器直传的伪造 `X-DTS-*` 头，沿用 `dts-analytics-clear-identity` 思路），同步预留 Keycloak OIDC（`GenericOAuthenticator`）备选开关。
3. 验证并加固 WebSocket 代理配置（`/jupyter/user/{user}/{server}/api/kernels/.../channels`）：确认 `Upgrade` / `Connection` 头透传、forward-auth 握手放行及长连接空闲超时不中断正在运行的内核单元。
4. 配置 JupyterHub 内部服务 Token 仅对 `dts-platform` 内网容器可达，不暴露到公网/宿主机端口。

**完成条件**　已登录 DTS 门户的用户访问 `/jupyter` 无需二次输入账号密码；未登录访问返回 302 跳转平台登录页或 401；iframe 内嵌 JupyterLab 与 Notebook 无 CSP/X-Frame-Options 报错，WebSocket 内核连续运行 30 分钟不断连。

**验证记录**　尚未执行。在 [C14](../../../../it/README.md#c14) 下登记网关路由检查、免登与 WebSocket 抓包验证记录。
