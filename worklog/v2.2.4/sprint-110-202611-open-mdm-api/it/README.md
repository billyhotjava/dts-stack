# Sprint-110 集成验收证据

状态：84.99 开发测试环境首轮联调已完成（2026-11-16），评审修复复测、T02 复测完成（2026-11-17）；84.99 已整体升级到 36cc36af5，所级数据管理员页面走查第 1～7 步通过（2026-11-17，见文末）；T02 要求的 25.38 模拟现场验收尚未执行。

## F6～F8 交付状态

| 范围 | 源码与开发验证 | ARM64 构建与交付 | 部署与真实验收 |
| --- | --- | --- | --- |
| [F6 对外接口合并](../features/F6-对外接口合并为一套/README.md) | `063bd250b` 基础实现，`12c5fa7a8` 增加 T09 编码行为；本机验证见 Feature | 1120 `fd3523ea6` 正式镜像已归档 | 84.99 首版运行核对时，主数据探活 200，`/openapi/data` 仍为 404，内部目录为 401。路由与凭据迁移后，待实测统一令牌、旧入口 410、密级限制及服务不可用分支 |
| [F7 数据产品重构](../features/F7-数据产品重构/README.md) | T01～T06 本机实现和验证已记录 | 同一 1120 批次包含 F7 | 84.99 首版 F8 复核已见产品草稿与成员。F7 的成员迁移、详情抽屉和发布/下线完整页面验收待补 |
| [F8 产品发布与共享](../features/F8-数据产品发布与共享/README.md) | 首版与 `3630b8a5f` 补差实现均有本机记录 | 同一 1120 批次包含补差后的应用镜像，清单记录该批未部署 | 84.99 已观察到首版的两组运行版本 `291707573`、`a37b425f3`；补差版本升级后待实测批量发布、限期授权、持真实令牌查询与撤权后拒绝 |
| [F9 用友 ERP 接入](../features/F9-用友ERP接入与API引擎重构/README.md) | `8797708a3`、`5d4d20add` 及本机补差修复（legacy Compose、401 自动清缓存重登、`snapshotScope` 放宽、`OpmCredential.jar` 预编译与 V0.7 规范同步）本机测试通过 | 待本机整理分叉并推送 `origin/v2.2.4` 后在 84.99 按 `imgversion.conf` 构建 ARM64 镜像与交付包 | 未执行；已备好 [对接启动确认单](../features/F9-用友ERP接入与API引擎重构/assets/yonyou-erp-kickoff-checklist.md) 与 V0.7 Word 规范，待用友答复 §6、网络放行、84.99 容器实测及真实测试账套对账（同步回填 PG-107 / S10DC-353） |

正式镜像归档、镜像 ID、源提交和校验和见 [1120 镜像清单](../../s10/20261120-disc-images.json)。已有 dataservice 的部署还需用包含匹配升级工具的正式包核对路由与服务间凭据，见 F8 的运行差距记录。F1～F5 的主数据实测仍以以下批次为准。25.38 正式验收、审计员页面、四态截图和真实 Chrome 95 页面回归待执行。

## 2026-11-16 首轮环境与版本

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
| IT-01 | 组织和部门接口 | PASS | PASS | PASS | PASS：链路、四种参数组合、`X-Data-As-Of`、`Cache-Control: no-store` 通过；2026-11-17 灌入带编码测试主数据后 4 个部门逐字段一致，含停用部门和上级缺失部门（`parentCode` 输出院方原值，见下方 T02 复测） |
| IT-02 | 用户接口 | PASS | PASS | PASS | PASS：2026-11-17 修正人员来源（T02）后，5 个院方人员和 1 个本地人员逐字段一致；停用、兼职（数组/字符串）、密级 0/1/2/越界/缺省全部覆盖；身份证号不返回；内置管理员账号不导出 |
| IT-03 | 页面开通与令牌作废 | PASS | PASS | PASS | PASS：接口层新建、发令牌（只显示一次、`no-store`、详情不回显明文）、授权、白名单、作废、停用、启用全部通过；权限放宽到所级管理员（36cc36af5）后，xiezm（所级数据管理员）在页面上完成第 1～7 步并作废令牌（见文末“整体升级与页面走查”）；四态截图、Chrome 95 回归未做 |
| IT-04 | IP 白名单与可选上限 | PASS | PASS | PASS | PASS |
| IT-05 | 错误码 | PASS | PASS | PASS | PASS：401/403/400/404/405/429 实测通过；2026-11-17 清空快照后重启 dataservice，启动后第 11 秒返回 503 `SERVICE_UNAVAILABLE`，第 20 秒首次同步完成后返回 200 |
| IT-06 | admin/platform 停机时可用 | PASS | PASS | PASS | PASS |
| IT-07 | 审计补送 | PASS | PASS | PASS | PARTIAL：停机期间的调用审计恢复后全部送达，分类为“外部应用”；审计时间问题已于 55eb6dc9b 修复并复测通过；页面走查的管理操作以真实操作人 xiezm 进入 admin 审计（数据库核对）；admin 审计页面展示未走查（需要审计员账号） |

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
3. **84.99 主数据没有编码**：部门无 `dept_code`、无人员档案。2026-11-17 已经 MDM 接收接口灌入 `IT110*` 测试主数据并完成比对。
4. **人员导出读的是废弃表（已修复）**：`person_profile` 自 4d53821ba（2026-04-18）起已无写入，`/users` 实际总是空的；单测和契约测试用的是手工构造的 `PersonProfile`，所以没发现。**已于 d1e726107 修复**（F1/T02）：改读账号快照和院方推送明细。

## 尚未完成

- admin 审计页面展示（需要安全审计员账号登录 biadmin 查看“外部应用”分类）。
- F3/T04 四态截图（空、加载、出错、有数据）和 Chrome 95 回归。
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


## 2026-11-17 T02 修复与测试主数据复测（84.99）

| 项目 | 值 |
|---|---|
| 源码 SHA | `d1e7261074132881565bde772903af21184bd906`（干净克隆正式构建） |
| 交付包 | `dts-opmanager-upgrade-20261117-025739.tar.gz`（只含 dts-admin），sha256 `65b24d72e80e0be7dcd8d788380eb05147e4b01c19a2088e44f8d6b36781865d` |
| dts-admin:1.0.0 | `sha256:c60fa21590978c6c2e73ca68979ec8aa7e4cc6cffc7fe77febf27f3c1c3b4ed1`（镜像标签 revision 为上述 SHA） |
| dts-dataservice:1.0.0 | `sha256:edbdd871f08cee3d622b5c6c590fb1dbebd3aaa9d7cf25407a90afc3fbf669b6`（未变） |
| 部署 | 只重建 dts-admin；迁移 `20261117-01-organization-node-mdm-parent-code` 在存量库上执行成功 |
| 回滚镜像 | `dts-admin:rollback-20261117-55eb6dc9b` |

测试主数据（`evidence-20261117-84.99/it-s110-e.sh` 内的报文，经 admin 正式入口 `/api/mdm/receive` 推送，回调令牌只在容器内使用、不打印）：

- 部门：`IT110`（上级 `90` 不在 DTS 中）、`IT11001`、`IT11002`（停用）、`IT11003`（上级 `IT119` 不存在）。
- 人员：`it110u01`（密级 0，兼职数组，带测试身份证号）、`it110u02`（停用，密级 1）、`it110u03`（密级 2，兼职字符串）、`it110u04`（密级 `3`）、`it110u05`（不带密级）；另比对本地人员 `xiezm`。
- 这些人员已在 84.99 的 Keycloak 中开户（EMPLOYEE 角色），作为测试数据保留。

结果（`it-phase-e.log`）：

- 字段比对 0 处不一致：4 个部门各 10 个字段、5 个院方人员各 11 个字段、本地人员 9 个字段。
- T02：`IT11003` 的 `parentCode` 为院方原值 `IT119`（树上已挂到根，`parent_code` 为空）；`IT110` 为 `90`。`it110u04` 的院方密级 `3` 对外为 `"0"`，admin 每次导出记一行 `security-level-unknown count=1 output=0 samples=[it110u04=3]`；`it110u05` 无密级，取账号密级 `"0"`。
- 筛选 `status=0&orgCode=IT110` 只返回 `it110u02`；测试身份证号未出现在响应中；sysadmin 等内置账号未导出。
- 首次部署 503：停 dataservice、清空三张快照表后启动，第 11 秒 503（`{"status":-1,"code":"SERVICE_UNAVAILABLE",...}`），第 20 秒 200，快照恢复 5 人。
- 脚本里“5 persons applied”和“security-level-unknown”两项首轮判为 FAIL，原因是脚本按时间筛选时把 UTC 存储时间当成了北京时间；复核结果附在日志末尾，脚本已改为按记录 id 和相对时间判断。
- 本轮管理操作仍用测试身份 `it-s110-probe`，新增 3 条被拒审计（启用、发令牌、停用），未删除。

本机：admin 相关单测和 PostgreSQL 测试 115 项通过（含新增 `OpenMdmExportSourcePostgresIT` 3 项，用完整 `master.xml` 在空库迁移）；Testcontainers 镜像统一为 `postgres:17.6`（8d77bc29c）后 ingestion 31 项通过，platform 190 项中 144 项通过，46 项失败在 12 个类，原因是测试本身的表结构/Bean/数据问题，与镜像版本和本次改动无关，另一个 17.4 的运行中也是同样错误。

## 2026-11-17 整体升级与页面走查（84.99）

用户确认由本会话按 36cc36af5 整体升级 84.99（同时带上 F2、F3 模型建设和 S110 的改动），然后用 xiezm 做页面走查。

| 项目 | 值 |
|---|---|
| 源码 SHA | `36cc36af5`（干净克隆 `--reference` 正式构建，`DTS_BUILD_EXPECTED_SHA` 校验通过；构建前补导入离线依赖 `en_core_web_md-3.7.1`，sha 校验通过） |
| 运行文件包 | `/var/tmp/dts-release/s110f-runtime-36cc36af5.tar.gz`（`--pack --legacy --no-images`，与镜像构建同一 `DTS_BUILD_TIMESTAMP=20261117100357`），sha256 `91815dfc9bb39cd8918dd95a5faec599252497403af851ccdb5ec184dd44b63f`；镜像预先加载，不是完整离线首装包 |
| dts-admin:1.0.0 | `sha256:e9c61833d67cd5252e94b59710bb2e4a02c436efd59e1cb0080aa5f618793e16` |
| dts-platform:1.0.0 | `sha256:58488fbcbb9866695992cb852223fbeafb644f5db0b3bcf56d43cacad03a1728` |
| dts-ingestion:1.0.0 | `sha256:2f93b02594b9c7ff15cf21afa23a2fb79f7d5d22999b45fc8b5a86cd3eb0ef9f` |
| dts-dataservice:1.0.0 | `sha256:65d31a43b581507f44d86dafbba58e2ebd173ad7b8663145801450d8e07849c8` |
| dts-platform-webapp:1.0.0 | `sha256:8d9db789f070945d74c1515d7befe140895c34c1c7e681caaed35785138d1f0c` |
| dts-dbt:1.10.0 | `sha256:714325b433ac5e5c4a0f36f63892d90e299bee0e3fb962e9169a0b067be5520c` |
| dts-airflow-om:2.9.3-om | `sha256:d871b8e65969c04faa90bf88cf5886acf8ce40af7c7c2efb4f3acef017fa2aff` |
| dts-admin-webapp:1.0.0 | `sha256:f6b46a5e7f90747ca3f4597d17f554b6d9e028e77f2a4a36ee8a39c9944917ec`（96361d08d 之后没有源码改动，未重建） |
| 镜像标签 | 上面 7 个重建镜像的 `org.opencontainers.image.revision` 均为 `36cc36af5` |
| 升级方式 | `bin/dts-upgrade-lite plan` 后 `apply --yes`（`--target /data/dts-stack --source/--images-dir/--extra-dir` 指向解压的运行文件包）；预览风险清单 0 行、`.env` 与 compose 无差异、PG 17→17；运行文件新增 5、备份后更新 8、保留现场 19 |
| 预览/升级记录 | `/data/dts-stack/logs/upgrade-lite-20261117-101037`（plan）、`/data/dts-stack/logs/upgrade-lite-20261117-101059`（apply，PG 冷备份在 `backup/services/dts-pg/data`） |
| 回滚镜像 | `*:rollback-20261117-pre36cc`（admin、platform、platform-webapp、ingestion、dbt、airflow-om）；dataservice 用 `dts-dataservice:rollback-20261117-55eb6dc9b` |

### 升级中遇到的问题：platform 迁移要求先结束运行中的模型运行

apply 在启动阶段失败：dts-platform 迁移 `20261116_20_model_run_plan.xml::20261117_23_model_output_claim` 的前置条件要求“没有占用中的业务运行”（`operational_active_claim_key` 为空），84.99 上有 1 条，platform 反复重启，platform-webapp 因依赖未就绪没有启动；changeset 20～22 已执行。

- 占用来自 2026-11-10 的一组运行（`pipeline_run_group_id=df0cfbec-3101-315f-a915-4072a454898f`，模型 `biz_dwd_patent_register`，8 条均为 `QUEUED`）。它在 Airflow 中没有任何运行记录；派发记录状态 `UNKNOWN`，错误码 `MODEL_OPERATIONAL_DISPATCH_RECOVERY_FAILED`，旧版本一直在重试恢复，到停机为止都失败。
- 经用户确认，按产品“取消运行”的同一逻辑（`PlanOperationalRunRepository.finalizeCancelled`）结束：8 条运行改为 `CANCELLED`、消息 `MODEL_RUN_CANCELLED`、清空占用；派发记录改为 `FAILED`、错误码 `MODEL_RUN_CANCELLED`。新列 `operational_output_claim_key` 当时还没建，所以未写。修改前的行导出在 84.99 `/var/tmp/dts-release/drain-20261117/`（`SHA256SUMS` 同目录）。
- 之后 platform 在下一轮启动中执行完 changeset 23～26（10:30:55）并健康；手工启动 platform-webapp。apply 因中途退出没有执行 `postcheck`，手工补做：三个 Airflow 容器以 uid 50000 导入 `dts_runtime.dbt_task_factory` 成功；compose 中只有 3 个一次性初始化容器未运行（均以 0 退出）；`bi`、`biadmin` 入口 200，开放接口不带令牌 401。
- **给 F2/F3 的提醒**：这个前置条件在 F3 升级预览（`it/f3-modeling/arm64-closeout-20261117`）中没有体现，预览风险清单为 0 行；25.38 和现场升级前需要先查 `select count(*) from modeling_pipeline_run where run_purpose='OPERATIONAL_RUN' and operational_active_claim_key is not null`，不为 0 时先在页面上取消或等运行结束。是否把它加进 `dts-upgrade-lite plan` 的风险检查，由 F2/F3 决定。

### 页面走查（xiezm，所级数据管理员 `ROLE_INST_DATA_OWNER`）

脚本 `evidence-20261117-84.99/walk-f3/walk-f3.cjs`（Playwright，从本机经 84.99 的域名访问；密码只从环境变量传入，未写入任何文件；发放的令牌只写到本机临时文件，截图前做了模糊，用完已删除）。截图在同目录。

| 步骤 | 结果 | 截图 |
|---|---|---|
| 修改前 | xiezm 只看到“我的令牌”页签 | `00-before-fix-no-external-apps-tab.png` |
| 1 打开数据服务中心 → 访问令牌 → 外部应用 | PASS：xiezm 看到“我的令牌”“外部应用”两个页签 | `01-external-apps-tab.png` |
| 2 新建外部应用 `it110walk` | PASS：201，保存后自动打开详情抽屉，创建人 xiezm | `02-create-form.png`、`03-created-detail-drawer.png` |
| 3 接口授权（部门、人员） | PASS：200，“接口授权已保存” | `04-grants.png` |
| 4 IP 白名单 `192.168.32.1` | PASS：200（升级时 `dts-core` 网络重建，Traefik 看到的来源地址从 192.168.16.1 变为网关 192.168.32.1） | `05-ip-allowlist.png` |
| 5 发放令牌（365 天） | PASS：201，弹窗“只显示这一次”，关闭后列表只显示尾号 | `06-token-shown-once-blurred.png`、`07-token-list.png` |
| 6 第三方调用 | PASS：在 84.99 上用该令牌调用 `/openapi/mdm/v1/depts`、`/users` 均 200 | — |
| 7 调用统计 | PASS：抽屉“调用统计”显示当日部门 1 次、人员 1 次、失败 0；列表“今日调用”为 2，与 `ds_call_counter_daily` 一致 | `08-call-stats.png`、`09-list-today-calls.png` |
| 收尾：作废令牌 | PASS：页面作废成功，`ds_app_token.revoked_by=xiezm`；应用 `it110walk` 保持启用、无有效令牌 | `10-token-revoked.png` |

审计核对（admin `audit_entry`，`source_system=dataservice`、`module_name=外部应用`）：新建、授权、白名单、发放令牌、作废均以真实操作人 `xiezm` 记录，结果 SUCCESS；两次开放接口调用记为“S110走查应用 调用 mdm.depts / mdm.users”（`_system:open-api`，来源 192.168.32.1）。另有 2 条 10:32 的“未识别的调用方”失败记录，是升级后不带令牌的探测请求。走查脚本的第 3、4 步因定位问题重跑过，所以授权和白名单各有 2～3 条重复的保存记录。

四个阶段：源码/测试 PASS（本机单测，见前几节）；正式构建/运行文件包 PASS；容器部署 PASS（中途按上文处理迁移前置条件）；真实页面验收：F3 第 1～7 步 PASS，四态截图、Chrome 95、admin 审计页面未做。

## F10 全平台统一部门编码验收状态

[F10 方案](../features/F10-全平台统一部门编码/README.md) 承接 Sprint107/F4 剩余范围。本地回归基线为 `575351570` 的手工调部门修复。 [发布风险与恢复边界](../features/F10-全平台统一部门编码/assets/release-plan.md)

| 阶段 | F10 当前状态 | 后续证据 |
|---|---|---|
| 源码与测试 | NOT_RUN | 当前组织、人员、授权画像，统一写入与消费、存量迁移与权限回归 |
| 正式构建与交付包 | NOT_RUN | 84.99 同一提交的 ARM64 制品、清单和校验，备份副本升级与回退 |
| 容器部署 | NOT_RUN | 经确认的目标环境、镜像 ID、配置与数据库对账。回归基线 `575351570` 已于 2026-11-25 21:18 部署到 84.99，不代表 F10 部署，镜像见下表 |
| 真实页面和业务验收 | NOT_RUN | 证书登录、Chrome 95、调部门、跨部门大屏和外部主数据消费 |

84.99 回归基线运行记录（2026-11-25 只读核对，Compose 项目 `dts-stack`，部署目录 `/data/dts-stack`，镜像标签均为 `1.0.0`，revision 标签均为 `575351570208a0f1ee515da91780d11a4f49b35f`）：

| 服务 | 镜像 ID | 启动时间（UTC） |
|---|---|---|
| dts-admin | `sha256:7c3b47cec87d4391e1fc312aa73390b62b3c8637f8cbd5110e76bbd28df82ceb` | 2026-11-25 13:17:57 |
| dts-admin-webapp | `sha256:d24af942de1cc6f4898d36417dcd7bc36747fca70e6aa736e88a01082f93cfba` | 2026-11-25 13:17:57 |
| dts-ingestion | `sha256:0c762f3d0821be8dfb0e3695eacbd6c79ac727da40f0517c5fc2c87417b10be4` | 2026-11-25 13:17:57 |
| dts-platform | `sha256:1c09662025ddaf2e95ed0dc985bcce5652fddc3c79fe12fd393dcb72e96dcdfd` | 2026-11-25 13:18:29 |
| dts-platform-webapp | `sha256:ef2457569e388233de6fb1f7d4c7045051f112c28c31c86337a3408b9b26f785` | 2026-11-25 13:19:11 |

84.99 `/root/Downloads` 下未找到这次部署对应的交付包、`delivery-manifest.json` 或升级报告，部署方式和包校验和待补记；在补齐前，这条记录只说明运行中的镜像版本，不作为正式交付证据。
