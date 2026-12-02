# DTS 数据管理平台 v2.2.5 性能压测方案、异常测试矩阵与自动化压测套件

- **对应协议事项**：`PG-081`（用户数无限制、在线 ≥1000、并发 ≥200）、`PG-082`（单表查询 ≤3s、复杂查询 ≤6s）、`PG-083`（常用核心功能及接口 ≥500 QPS）、`PG-084`（功能/性能/接口完整内部测试报告）、`PG-085`（压力/异常/故障场景测试证据）、`PG-076`（交付手册联动）
- **交付状态**：**完整压测方案与可执行基线压测脚本（[scripts/benchmark-dts-api.sh](scripts/benchmark-dts-api.sh)）已交付并通过 `bash -n` 静态校验；正式压测数据必须基于 `v2.2.5` 最终 ARM64 正式交付包在鲲鹏目标环境实测采集并归档原始日志，本文严禁编造任何未实测的性能数值。**

---

## 1. 协议性能指标与验收门禁红线

| 协议编号 | 压测场景 | 协议指标要求 | 验收通过判定标准（PASS 门禁） |
|---|---|---|---|
| `PG-081` | 用户容量、在线与并发能力 | 平台用户数无硬性授权上限；在线用户 ≥ 1000；并发用户 ≥ 200 | ① 核验源码与 Keycloak 配置无 License 用户数硬上限；② 模拟 1000 活跃会话 + 200 并发持续运行 ≥ 15 分钟，错误率 < 0.5%，无 OOM/连接池耗尽 |
| `PG-082` | 单表查询与复杂查询响应时延 | 单表查询 ≤ 3s；复杂查询（多表关联/聚合）≤ 6s（按原文排除文件传输、大模型运算等资源密集场景） | 压测数据集 ≥ 10 万行（明细）/ ≥ 50 万行（大表）下，P95 响应时间满足：单表 ≤ 3000ms、复杂关联聚合 ≤ 6000ms |
| `PG-083` | 常用核心功能与开放接口吞吐量 | 常用核心功能及接口 ≥ 500 QPS（**严禁仅用 `/ping` 单个健康检查代替**） | 混合核心业务接口（OpenAPI 数据查询 + 元数据查询 + 字典查询 + BI 看板核心 KPI 查询）稳态持续 5 分钟吞吐 ≥ 500 QPS，错误率 < 1% |
| `PG-085` | 压力、异常与故障恢复场景 | 覆盖输入异常、越权/限流、上游依赖不可用、采集/脚本中断重跑 | 全部异常场景返回明确错误码与日志六要素，数据不损坏、不重复累积、不暴露敏感原值 |

---

## 2. 压测环境与数据规模约定（实测时如实填写）

| 登记项 | 鲲鹏实测环境填写要求（严禁留空或估填） |
|---|---|
| 目标交付版本与源码 SHA | `v2.2.5` @ `<actual-git-sha>`（与 `imgversion.conf` 镜像 Digest 一致） |
| 服务器硬件规格 | CPU 型号与核数（鲲鹏 ARM64）、物理内存、磁盘类型/IOPS、网卡速率 |
| 压测施压机与网络隔离 | 独立施压节点，确保不与被测容器争抢 CPU/内存，网络 RTT < 1ms |
| 数据库数据规模 | 采购/财务/质量/项目 ODS+DWD+DWS+ADS 实测总行数、索引与 `ANALYZE` 状态 |
| 关键连接池与 JVM 参数 | `dts-platform` / `dts-dataservice` / `dts-analytics` `-Xmx`、HikariCP `maximum-pool-size`、PG `max_connections` |

---

## 3. 自动化压测套件使用说明（`scripts/benchmark-dts-api.sh`）

本交付包附带零外部重依赖（仅需 `bash` + `python3` 标准库，完全兼容离线鲲鹏环境）的并发基准测试脚本 [scripts/benchmark-dts-api.sh](scripts/benchmark-dts-api.sh)，覆盖三类核心压测场景并自动输出 JSON 原始报告（含吞吐 QPS、P50/P95/P99/Max 时延、HTTP 状态码分布与阈值判定）。

### 3.1 干跑检查执行计划（无需联网或运行服务）
```bash
bash docs/delivery-v2.2.5/scripts/benchmark-dts-api.sh \
  --scenario all \
  --base-url https://dts.example.internal \
  --api-code proc_plan_exec \
  --screen-id 1 \
  --database-id 1 \
  --concurrency 200 \
  --requests 10000 \
  --dry-run
```

### 3.2 鲲鹏环境正式实测命令示例
```bash
# 1. OpenAPI 核心接口吞吐压测（PG-083：数据查询 JSON/XML/CSV + 元数据 + 字典混合场景，强制校验 >=500 QPS）
bash docs/delivery-v2.2.5/scripts/benchmark-dts-api.sh \
  --scenario openapi \
  --base-url https://<target-host> \
  --token "<external-app-bearer-token>" \
  --api-code "<published-data-api-code>" \
  --concurrency 64 \
  --requests 20000 \
  --output-json /tmp/bench-openapi-pg083.json

# 2. BI 真实单表 SQL 查询与复杂多表聚合查询时延压测（PG-082：分别校验单表 P95 <=3000ms、复杂聚合 P95 <=6000ms）
bash docs/delivery-v2.2.5/scripts/benchmark-dts-api.sh \
  --scenario bi \
  --base-url https://<target-host> \
  --token "<platform-user-jwt>" \
  --database-id "<analytics-database-id>" \
  --concurrency 50 \
  --requests 2000 \
  --output-json /tmp/bench-bi-pg082.json

# 3. 离线/批量采集吞吐与预检压测（PG-081/085）
bash docs/delivery-v2.2.5/scripts/benchmark-dts-api.sh \
  --scenario ingestion \
  --base-url https://<target-host> \
  --token "<platform-user-jwt>" \
  --concurrency 16 \
  --requests 200 \
  --output-json /tmp/bench-ingestion-pg085.json
```

> **全指标分项门禁说明**：脚本强制将单表查询（默认 `<= 3000ms`）、复杂多表聚合 BI 查询（默认 `<= 6000ms`）、核心接口并发吞吐（默认 `>= 500 QPS`）与错误率（默认 `<= 1%`）全部纳入 `protocolGateSummary` 与退出码判定，任一分项不达标均返回非 `0` 退出码，同时完整保留各接口原始耗时分位与 QPS；支持通过 `DTS_BENCH_SINGLE_TABLE_SQL` / `DTS_BENCH_COMPLEX_BI_SQL` 等环境变量适配现场表名与阈值。

> **大规模 1000 在线 / 200 并发长稳压测建议**：除本冒烟与并发脚本外，针对 `PG-081`（1000 在线会话持续 15～30 分钟长稳）可在施压机离线部署 Apache JMeter 5.6+ 复用本脚本相同的接口路径、鉴权头与校验断言，并同步采集服务端 `vmstat` / `docker stats` / `pg_stat_activity` 原始监控曲线一并归档。

---

## 4. 异常、边界与故障场景测试矩阵（`PG-085`）

| 用例编号 | 测试类别 | 注入条件 / 操作步骤 | 预期结果与一致性校验 | 证据采集形式 |
|---|---|---|---|---|
| `ABN-01` | 畸形输入与超限拦截 | 上传损坏 `.json` / 错误格式 `.log` / 扩展名伪造 `.doc` 文件 | 明确报错定位到行号/魔数不符，ODS 零脏数据写入 | 界面报错截图 + 数据库行数=0 |
| `ABN-02` | 越权与密级拦截 | 低密级或无授权外部应用调用 `/openapi/data/v1/{code}`、`/write` 或传入超限 `maxLevel` | 返回 HTTP 403/400，审计中心记录六要素（含源/目标 IP 与拒绝原因） | 响应报文 + 审计中心截图 |
| `ABN-03` | 高频限流保护 | 外部应用超出配置 QPS 上限持续发压 | 返回 HTTP 429，不影响其他正常应用调用，限流窗口后自动恢复 | 脚本状态码分布 + 审计记录 |
| `ABN-04` | 依赖服务不可用降级 | 短暂停止 `dts-platform` 后调用 `dts-dataservice` MDM 接口与数据 API | MDM 本地快照接口仍正常 200 返回；数据 API 优雅返回 503 且不崩溃 | `curl` 响应记录 + 服务日志 |
| `ABN-05` | 采集/脚本中断重跑幂等 | 采集或脚本执行中触发取消/超时，随后重新发起同批次重跑 | 状态正确置为 `CANCELLED`/`FAILED` 并保留日志；重跑后 STG/DWD 无重复累计 | 任务日志 + 对账 SQL 结果 |
| `ABN-06` | 备份链断裂安全兜底 | 在未开启 `summarize_wal` 或无父全量时执行 `bin/dts-backup --mode incremental` | 脚本自动告警并安全回退执行全量备份，校验和与 `--restore-check` 通过 | 备份执行原始日志 |

---

## 5. 压测结果归档登记表（待鲲鹏实测后如实回填）

| 压测项 | 对应 PG | 执行时间 | 交付版本 SHA | 并发/样本量 | 实测 QPS / P95 时延 / 错误率 | 判定结论 | 原始日志文件路径 |
|---|---|---|---|---|---|---|---|
| 在线与并发长稳 | `PG-081` | `NOT_RUN` | 待填 | 待填 | 待实测 | `PENDING_KUNPENG_RUN` | 待归档 |
| 单表与复杂查询时延 | `PG-082` | `NOT_RUN` | 待填 | 待填 | 待实测 | `PENDING_KUNPENG_RUN` | 待归档 |
| 核心接口混合吞吐 | `PG-083` | `NOT_RUN` | 待填 | 待填 | 待实测 | `PENDING_KUNPENG_RUN` | 待归档 |
| 异常与故障场景矩阵 | `PG-085` | `NOT_RUN` | 待填 | 待填 | 待实测 | `PENDING_KUNPENG_RUN` | 待归档 |
