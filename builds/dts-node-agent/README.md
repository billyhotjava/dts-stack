# DTS Node Agent (`dts-node-agent`)

轻量计算节点代理，用于替代高风险、配置繁琐的 Docker 2376 mTLS 暴露方式。

## 核心能力
- **全量硬件探活**（`GET /api/v1/hardware`）：自动读取宿主机 CPU 型号/路数/核数、内存总量、OS 版本、本地磁盘、网卡、Docker 版本以及加速卡清单（支持海光 DCU `hy-smi`、NVIDIA GPU `nvidia-smi` 或纯 CPU 节点）。
- **实时加速卡指标**（`GET /api/v1/metrics`）：返回显存占用、利用率、温度与功耗，无需额外维护独立 Exporter。
- **受控工作台容器调度**（`POST /api/v1/workspaces`、`GET/DELETE /api/v1/workspaces/{sessionId}`、`GET /api/v1/containers`）：供 `dts-jupyterhub` 与 `dts-platform` 按白名单镜像与指定卡位起停工作台及对账。

## 方式一：宿主机直接运行（零依赖，仅需 Python 3）

```bash
DTS_NODE_AGENT_TOKEN="change-me-strong-token" \
DTS_NODE_AGENT_PORT=9108 \
python3 builds/dts-node-agent/agent.py
```

## 方式二：Docker 容器运行

```bash
docker run -d --name dts-node-agent --restart unless-stopped \
  --network host \
  -e DTS_NODE_AGENT_TOKEN="change-me-strong-token" \
  -e DTS_HOST_PROC=/host/proc \
  -e DTS_HOST_SYS=/host/sys \
  -e DTS_HOST_ETC=/host/etc \
  -v /proc:/host/proc:ro \
  -v /sys:/host/sys:ro \
  -v /etc/os-release:/host/etc/os-release:ro \
  -v /var/run/docker.sock:/var/run/docker.sock \
  dts-node-agent:1.0.0
```
