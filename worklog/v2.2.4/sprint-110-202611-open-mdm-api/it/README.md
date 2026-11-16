# Sprint-110 集成验收证据

状态：84.99 开发测试环境首轮联调已完成（2026-11-16），评审修复复测完成（2026-11-17，见文末）；T02 要求的 25.38 模拟现场验收尚未执行（25.38 当前关机）。

## 本轮环境与版本

| 项目 | 值 |
|---|---|
| 环境 | 116.204.84.99（鲲鹏 ARM64，开发测试环境），部署目录 `/data/dts-stack` |
| 源码 SHA | `fe46140b3adc66cd454b052ed75561afce56b456`（v2.2.4，干净克隆 `/var/tmp/dts-release/v2.2.4-fe46140b3` 正式构建，`DTS_BUILD_EXPECTED_SHA` 校验通过） |
| 交付包 | `dts-opmanager-upgrade-20261116-202259.tar.gz`，sha256 `8e7c946306b8804f142814f254c7ebf091c00481a24f1fad565af4af60f4f229`；构建前 31 项交付契约测试全部通过 |
| dts-admin:1.0.0 | `sha256:1ea57d1e18a4914e9b3dd378c14003f5c0bd103459b8728d67b50e208f33f563` |
| dts-platform:1.0.0 | `sha256:83fe29ab57280f9ce6651e29f4908c3cd21b7d989f0f1e2acbf01633a2412e4f` |
| dts-platform-webapp:1.0.0 | `sha256:80633c0cf3e6ee96da7100d07f51b53ef669899a7c5038d2985a50aed7e47aed` |
| dts-dataservice:1.0.0 | `sha256:5958f5ea9cfe771df8377623ece51c40eb126d2ba4593f79297e663fb3864560` |
| 镜像标签 | 四个镜像的 `org.opencontainers.image.revision` 均为上述 SHA |
| 部署方式 | 用交付包的 `docker-compose.legacy.yml`、`imgversion.conf` 替换部署目录同名文件（原文件备份为 `*.bak-20261116-s110`），`.env` 追加 5 个新变量，在运行中的 dts-pg 建 `dts_dataservice` 库和同名角色，`--no-deps --force-recreate` 重建 4 个服务；其他服务未停 |
| 回滚镜像 | `dts-admin:rollback-20261116-96361d08d`、`dts-platform:rollback-20261116-ca276afbb`、`dts-platform-webapp:rollback-20261116-4cabec8b7` |

部署过程记录：第一次用 dac8e78ec 的包部署时 dts-platform 启动失败（`ModelSpecWriteAccessPort` 有两个实现，Spring 无法选择，问题来自 1576fdd6c）。当时先用回滚镜像恢复 platform，修复提交为 fe46140b3（构造参数改为 `ModelSpecPlanWriteAccessPort`，并新增 `UnambiguousConstructorInjectionTest` 在单测阶段拦截同类问题），再从 fe46140b3 重新正式构建四个镜像并部署。

## 结果汇总

| 编号 | 内容 | 源码/测试 | 构建/交付包 | 容器部署 | 真实联调（84.99） |
|---|---|---|---|---|---|
| IT-01 | 组织和部门接口 | PASS | PASS | PASS | PARTIAL：链路、四种参数组合、`X-Data-As-Of`、`Cache-Control: no-store` 通过；84.99 的部门都没有编码，返回空列表，字段内容未实测 |
| IT-02 | 用户接口 | PASS | PASS | PASS | PARTIAL：同上；84.99 没有人员档案，`identityCard` 只由单测和契约测试验证 |
| IT-03 | 页面开通与令牌作废 | PASS | PASS | PASS | PARTIAL：接口层新建、发令牌（只显示一次、`no-store`、详情不回显明文）、授权、白名单、作废、停用、启用全部通过；页面走查未做（需要用户登录） |
| IT-04 | IP 白名单与可选上限 | PASS | PASS | PASS | PASS |
| IT-05 | 错误码 | PASS | PASS | PASS | PARTIAL：401/403/400/404/405/429 实测通过；503 只在首次部署、快照还没同步时出现，本轮未截到，由单测覆盖 |
| IT-06 | admin/platform 停机时可用 | PASS | PASS | PASS | PASS |
| IT-07 | 审计补送 | PASS | PASS | PASS | PARTIAL：停机期间的调用审计恢复后全部送达，分类为“外部应用”；审计时间问题已于 55eb6dc9b 修复并复测通过；审计页面展示未走查 |

自动化脚本与输出：`evidence-20261116-84.99/`（`it-s110-{a,b,c}.sh` 与 `it-phase-{a,b,c}.log`；外网出口 IP 已打码）。

## 逐项证据

测试方式：对外接口经 Traefik 调用（本机 `--resolve api.test.yuzhicloud.com:443:127.0.0.1`，外网另用公网 IP 验证）；管理接口在 dts-dataservice 容器内直接调用 `127.0.0.1:8084/api/apps`，带上 Traefik 认证后才会注入的身份头，测试身份为 `it-s110-probe`。Traefik 管理路由本身单独验证：未登录访问和伪造身份头都被拒绝（401）。

### IT-01 / IT-02

- `GET /openapi/mdm/v1/ping`（不带令牌）→ 200。
- 授权 `mdm.depts` 后 `depts` → 200，`users` → 403 `API_NOT_AUTHORIZED`；再授权 `mdm.users` 后 → 200。
- 两个接口各四种参数组合（无参数、`status=1`、`orgCode=9012`、`status=0&orgCode=9012`）均 200，响应头 `X-Data-As-Of: 2026-11-16 20:34:22`、`Cache-Control: no-store`，响应体 `{"status":200,"code":null,"message":"OK","data":[]}`。
- admin 内部导出：`{"version":"v1","generatedAt":"2026-11-16 20:38:00","count":0,"items":[]}`；admin 日志 4 条 `open-mdm.export.dept.skipped reason=DEPT_CODE_MISSING`（id 1201～1204）。
- 84.99 主数据现状：`organization_node` 4 行（S10、财务部、信息部、规划部）均无 `dept_code`/`org_code`；`person_profile` 0 行；`admin_keycloak_user` 6 行，均无 `person_code`。

### IT-03

- 新建应用 201；发令牌 201 且带 `Cache-Control: no-store`；应用详情不含令牌明文。
- 作废令牌后立即 401（同一进程内缓存已失效，0 秒生效）。
- 停用应用后新令牌立即 401；重新启用后立即 200。两个测试应用最后都保持“停用”。

### IT-04

- 白名单为空 → 403 `IP_NOT_ALLOWED`；非法 CIDR `10.0.0.0/33` → 400。
- 白名单只放 `203.0.113.7` 时，本机请求即使伪造 `X-Forwarded-For`、`X-Real-IP`、`Forwarded: for=` 为该地址，仍 403。
- 外网（公网 IP 直连）同样验证：白名单只放 `203.0.113.9`，伪造三种头均 403；审计记录的来源 IP 是真实出口地址（183.195.x.x），不是伪造值。
- 每秒上限 2：10 个并发 → 2 个 200、8 个 429（`RATE_LIMITED`）；每秒 1 次顺序调用 4 次全部 200。
- 不设上限：30 个并发全部 200。
- 说明：`it-phase-a.log` 中 “FAIL QPS limit 200=0 429=6” 是脚本写错（重复传 `-o/-w` 导致输出混在一起），上面是改正后的重测结果。

### IT-05

- 不带令牌、错误令牌、已作废、应用已停用 → 401 `TOKEN_INVALID`。
- IP 不在白名单 → 403 `IP_NOT_ALLOWED`；未授权接口 → 403 `API_NOT_AUTHORIZED`。
- `status=2`、`status=abc`、`orgCode=<x>`、`orgCode=a b` → 400 `PARAM_INVALID`。
- 未知路径 → 404 `NOT_FOUND`；POST → 405 `METHOD_NOT_ALLOWED`；超上限 → 429 `RATE_LIMITED`。
- 503：首次部署时快照尚未同步（本轮 20:15～20:20 期间），未截取响应；由 `OpenMdmQueryService` 单测覆盖，25.38 首次部署时补测。

### IT-06

- 20:34:31 `docker stop` dts-admin、dts-platform；停机期间 depts/users 各 5 次全部 200，30 秒后仍 200；管理接口列表 200。
- 恢复后两服务 healthy；快照 20:39:22 再次同步成功（`last_error` 为空）。

### IT-07

- 停机期间 10 次调用的审计留在 outbox（pending=10），转发日志 `audit_forward_retry ... TRANSPORT_ResourceAccessException`。
- 恢复后 outbox 清空，admin `audit_entry` 中 dataservice 记录从 53 增加到 64；分类 `source_system=dataservice`、`module_key=services.external-apps`、`module_name=外部应用`，操作人显示“外部应用调用”（`_system:open-api`），不在“未分类”。
- 内部接口防护：外部访问 `biadmin…/api/internal/open-mdm/v1/depts`、`bi…/admin/api/internal/…`、`api…/admin/api/internal/…` 均 403；容器内不带令牌、错误令牌 → 401，带服务令牌 → 200。

## 发现的问题

1. **测试身份的管理审计被 admin 拒收（预期内）**：admin 只接受真实存在的用户作为操作人，`it-s110-probe` 的管理操作审计返回 422 `NON_USER_ACTOR`。原实现会每 5 分钟重试一次并记 ERROR 日志；**已于 55eb6dc9b 修复**：被拒事件只记一次 ERROR，停止重试，保留记录，健康检查显示 `auditRejected`。84.99 目前保留 23 条测试身份的被拒记录（不再重试），是否删除待确认。
2. **admin 审计时间取接收时间（既有问题，已修复）**：`AuditRecorder.AuditBuilder.build()` 固定使用 `recorder.now()`，忽略推送方给出的 `occurredAt`（自 262e54bac 起，影响所有向 admin 推送审计的服务）；停机补送时审计时间变成送达时间（20:34:32 的调用记为 20:35:39）。**已于 55eb6dc9b 修复**：推送方给出时间时使用该时间，未给出时仍用记录时间。
3. **84.99 主数据没有编码**：部门无 `dept_code`、无人员档案，接口字段内容只能在有编码主数据的环境实测（25.38 或在 84.99 经 MDM 接收接口灌入测试数据）。

## 尚未完成

- 页面走查（F3 第 1～7 步）、审计页面展示：需要运维管理员账号登录浏览器。
- 字段内容逐项比对（IT-01/02）与 503（IT-05）：需要有编码的主数据或全新部署。
- T02 规定的 25.38 模拟现场正式验收。

## 2026-11-17 评审修复复测（84.99）

| 项目 | 值 |
|---|---|
| 源码 SHA | `55eb6dc9bb2ffcae19021032242e65b031ce1261`（干净克隆正式构建，31 项交付契约测试通过） |
| 交付包 | `dts-opmanager-upgrade-20261117-013552.tar.gz`（只含 dts-admin、dts-dataservice），sha256 `1a78a790f76f7fa2279b05f0113453fd380188975c1d9345931b795b0aa5d69d` |
| dts-admin:1.0.0 | `sha256:885265bdb6404973b3249ad33ddf586a461463140dace3080ee1078e6c39b58e` |
| dts-dataservice:1.0.0 | `sha256:edbdd871f08cee3d622b5c6c590fb1dbebd3aaa9d7cf25407a90afc3fbf669b6` |
| 部署 | compose、imgversion 与已部署一致，未改动；只重建 dts-admin、dts-dataservice；platform、webapp 仍为 fe46140b3 镜像（两者在 fe46140b3..55eb6dc9b 之间的改动来自其他提交，本轮未部署） |
| 回滚镜像 | `dts-admin:rollback-20261117-fe46140b3`、`dts-dataservice:rollback-20261117-fe46140b3` |

结果（`evidence-20261117-84.99/`，9 项通过、0 失败）：

- **审计时间**：01:40:06 停 admin，期间调用 3 次（均 200），恢复后 admin `audit_entry.occurred_at` 与调用时间逐条一致（如调用 `17:40:06.920786878Z`，记录 `17:40:06.920787`，送达 `01:41:34`）。
- **被拒审计**：部署前 20 条被拒记录累计已重试 1230 次；部署后约 9 分钟内这 20 条不再重试；本轮新产生的 3 条各只尝试 1 次，日志各一条 `audit_forward_rejected ... retry=stopped`；健康检查 `auditBacklog=0`、`auditRejected=20`（复测前）。
- 本机：admin 审计相关测试 96 项、PostgreSQL 审计测试 4 个类共 22 项通过；dataservice 单测 56 项、PostgreSQL 集成测试 2 项通过。

