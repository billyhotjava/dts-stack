# 交付基线（G0）

状态：**GAP**。下面各项由 F0-T01 填实，填实以后 G0 交付基线才能改为 PASS。

| 项 | 要求 | 当前 | 状态 |
|---|---|---|---|
| 开发与构建目录 | 84.99 `/opt/prod/s10/v2.2.3`，分支 `v2.2.3`，工作区干净 | 2026-10-28 开工时 HEAD = origin = `59cfc4288`，工作区干净 | PASS |
| 部署目录 | 84.99 `/data/dts-stack`，正式 Compose 管理 | 未核对当前运行的镜像和提交 | GAP |
| 访问入口 | 平台和大屏页面地址、Chrome 95 访问方式（HTTP 或 HTTPS） | 未记录；影响 D11 和 B6 的验证 | GAP |
| 测试账号 | 有大屏 write 权限的账号 A；只读账号 B（用于验证授权保留） | 未准备 | GAP |
| 测试数据库 | 能执行设备跟踪屏 SQL 的查询数据库（`biz_ads_eqp_tracking_board` 已构建） | 未核对 | GAP |
| 交付大屏 | `s10/it` 下的大屏 JSON 能用当前前端导入 | 2026-10-28 复跑：`content-index.json` 的 25 张屏导入和往返检查全部 PASS（F0-T01） | PASS |
| 前端测试环境 | 84.99 上 node:22-alpine 运行 tsc、vitest、biome | 2026-10-28 在开发目录直接运行通过；`node:test` 写的测试在 vitest 下显示 “No test suite found”，以 TAP 输出为准 | PASS |
| 后端测试环境 | dts-analytics 测试能在 84.99 运行 | 2026-10-28：`maven:3.9.9-eclipse-temurin-21` 离线运行（需 `seccomp=unconfined`，挂载整个仓库）。单元测试可用；`*IT` 在 H2 上执行到 `0052` 迁移就失败（原有问题）。需要真实数据库的用临时 `postgres:17.6` 容器（同样要 `seccomp=unconfined`，不开端口，用完删除），见 F1-T02 记录 | PASS（单元 + 临时 PostgreSQL） |
| GitNexus | 改符号前做影响分析 | 84.99 上 gitnexus CLI 不可用（已知） | 风险，按 sprint README §9 A1 处理 |
