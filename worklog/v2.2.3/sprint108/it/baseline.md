# 交付基线（G0）

状态：**GAP**。下面各项由 F0-T01 填实，填实以后 G0 交付基线才能改为 PASS。

| 项 | 要求 | 当前 | 状态 |
|---|---|---|---|
| 开发与构建目录 | 84.99 `/opt/prod/s10/v2.2.3`，分支 `v2.2.3`，工作区干净 | 2026-10-28 规划时 HEAD = origin = `8a454ab02` | 待开工时复核 |
| 部署目录 | 84.99 `/data/dts-stack`，正式 Compose 管理 | 未核对当前运行的镜像和提交 | GAP |
| 访问入口 | 平台和大屏页面地址、Chrome 95 访问方式（HTTP 或 HTTPS） | 未记录；影响 D11 和 B6 的验证 | GAP |
| 测试账号 | 有大屏 write 权限的账号 A；只读账号 B（用于验证授权保留） | 未准备 | GAP |
| 测试数据库 | 能执行设备跟踪屏 SQL 的查询数据库（`biz_ads_eqp_tracking_board` 已构建） | 未核对 | GAP |
| 交付大屏 | `s10/it` 下 19 个 JSON 能用当前前端导入 | `check_screens.cjs` 上次结果见 `s10/it/screens-verification.json`，未在本 Sprint 复跑 | GAP |
| 前端测试环境 | 84.99 上 node:22-alpine 运行 tsc、vitest、biome | 已有做法，未在本 Sprint 执行 | 待执行 |
| 后端测试环境 | dts-analytics 测试能在 84.99 运行 | 未核对 | GAP |
| GitNexus | 改符号前做影响分析 | 84.99 上 gitnexus CLI 不可用（已知） | 风险，按 sprint README §9 A1 处理 |
