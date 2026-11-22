# F6：对外接口合并为一套（外部应用统一接入）

**优先级**：P0
**状态**：IN_PROGRESS（2026-11-17 立项，方案经用户确认；代码与本机测试完成，提交 `063bd250b`；1120 已构建正式镜像，统一数据 API 的真实调用待复验）
**归属**：原为独立的 Sprint111，2026-11-18 按用户要求取消该 Sprint，作为 Sprint110 的 F6 继续跟踪；内容和编号（T01～T08、D1～D4）不变。
**分支**：`v2.2.4`
**来源**：[Sprint110](../../README.md) ADR-5 原定“platform 的 `svc_token`、`/openapi/{code}` 保留但不再扩展，后续迁入 dataservice（另立 Sprint），避免长期两套令牌”。2026-11-17 用户检查“数据 API 管理”和“共享交换 → 外部应用”后要求“合并成一套，否则容易产生歧义”。

## 目标

第三方系统只有一种接入方式：在“共享交换 → 外部应用”登记应用、发放令牌、配置 IP 白名单、勾选接口；同一个令牌既能调主数据接口，也能调“数据 API 管理”中发布的数据接口。对外只有一个入口（`https://<api 域名>/openapi/...`，由 dts-dataservice 处理），只有一套令牌、授权、限额、调用统计和审计。

## 现状（合并前两套并存）

| | 数据 API（dts-platform） | 外部应用（dts-dataservice，S110） |
|---|---|---|
| 入口 | `POST <api 域名>/platform/openapi/<编码>`、`/batch` | `GET <api 域名>/openapi/mdm/v1/depts|users` |
| 令牌 | 个人令牌（“我的令牌”，`svc_token`），任何人可自助生成 | 应用令牌，所级管理员发放 |
| 数据范围 | 令牌生成人的人员密级 + 部门（数据集必须有密级列和部门列） | 主数据全量 |
| IP 白名单 | 无 | 必须配置 |
| 限额 | 接口级 QPS、日调用量 | 应用级每秒上限（可选） |
| 测试调用 | 按字段定义拼出假数据，不查询数据集 | — |
| 响应 | 含实际执行的 SQL（`effectiveSql`） | 统一 `{status,code,message,data}` |

## 用户决定（2026-11-17）

| 编号 | 问题 | 决定 |
|---|---|---|
| D1 | 外部应用调数据 API 时数据范围由什么决定 | **密级作为可选项，不作为必选项**：外部应用可选设“最高密级”，不设就不按密级拦截；设了则密级高于上限的接口不能授权、调用时只返回不高于上限的行（数据集有密级列时）。不按部门过滤行。 |
| D2 | “我的令牌” | **移除页签，个人令牌不能对外调用**。内部服务令牌（`service:<服务名>`）不受影响。 |
| D3 | 旧入口 `/platform/openapi/<编码>` | **直接停用**：返回 410，并写明新地址；不保留兼容代码。 |
| D4 | 限额放在哪一级 | **只按应用限**：保留外部应用的“每秒调用上限”，数据 API 表单去掉 QPS、日调用限制。 |
| D5 | 服务编码手填还是自动生成（2026-11-18） | **系统按数据集表名带出默认编码，可改，创建后锁定**。编码就是对外地址最后一段和授权编码 `data.<编码>`，改了第三方调用和已有授权都会失效；纯自动生成（随机串/序号）第三方看不懂，中文名称也转不出好认的编码。 |

## 合并后的结构

```
第三方 ─HTTPS─► Traefik  Host(<api 域名>) && PathPrefix(/openapi)
                 └─► dts-dataservice  令牌 → IP → 接口授权 → 应用每秒上限 → 统计 + 审计
                       ├─ /openapi/mdm/v1/*        本地主数据快照（admin 停机仍可用，不变）
                       └─ /openapi/data/v1/<编码>   转发 dts-platform 内部查询接口
                            POST /api/internal/data-api/v1/<编码>/query|batch
                            （服务令牌 X-DTS-Service=dts-dataservice；携带应用编码与可选最高密级）
<api 域名>/platform/openapi/** ─► dts-platform 返回 410（新地址提示）
```

- 授权编码：主数据仍为 `mdm.depts`、`mdm.users`；数据 API 为 `data.<编码>`（如 `data.contract.subjects`）。
- 数据 API 的定义（数据集、返回字段、密级、发布/下线）仍在“数据 API 管理”维护；platform 只执行查询和字段打码，不再认证调用方、不再限流、不再写“对外调用”审计（由 dataservice 统一记录）。
- 可授权的数据 API 列表：dataservice 在管理端打开“接口授权”或保存授权时向 platform 内部目录接口实时读取（只列已发布的）。platform 停机时：主数据接口照常；数据接口返回 503；授权页提示“数据 API 目录暂不可用”，不能保存数据接口授权。
- 对外响应不再返回 SQL。

## Task

| ID | 模块 | 内容 | 状态 |
|---|---|---|---|
| T01 | dts-platform | 内部查询接口 `/api/internal/data-api/v1/<编码>/query|batch`、目录接口 `/catalog`，只接受 `dts-dataservice` 服务令牌；查询改为“调用方=外部应用 + 可选最高密级”，去掉部门过滤和接口级限额；数据集无密级列时只按接口密级判断 | DONE（本机） |
| T02 | dts-platform | 旧 `/openapi/**` 统一返回 410；删除个人令牌对外认证路径与“我的令牌”接口；服务令牌保留 | DONE（本机） |
| T03 | dts-platform + webapp | 数据 API 管理：去掉方法、QPS、日调用；路径显示为对外地址 `/openapi/data/v1/<编码>`；“测试调用”改为真实试查（前 10 行，按当前登录人的人员密级）；去掉一直禁用的“启用”“查看审计”和重复的“查看调用” | DONE（本机） |
| T04 | dts-dataservice | `/openapi/data/v1/<编码>`（POST，含 `/batch`，JSON/XML）转发 platform；错误映射（不存在/未发布 404、参数错误 400、platform 不可用 503）；授权目录合并主数据 + 数据 API；外部应用新增可选“最高密级”（新列，Liquibase） | DONE（本机） |
| T05 | webapp | “共享交换”去掉“我的令牌”页签，只保留外部应用（非所级管理员显示无权限提示）；外部应用表单加“最高密级（可选）”；接口授权按“主数据 / 数据 API”分组 | DONE（本机） |
| T06 | 部署 | Traefik：dataservice 路由改为 `PathPrefix(/openapi)`；新增 `DTS_DATASERVICE_TO_PLATFORM_TOKEN`（platform 信任、dataservice 携带）；两份 compose 与升级说明 | 本机实现已验证；84.99 后续核对仍为旧路由和缺成对凭据，部署配置迁移待复验 |
| T07 | 验证 | 本机单测/集成测试；84.99 正式构建、部署、真实调用（含旧入口 410、个人令牌被拒、密级上限、platform 停机时数据接口 503 而主数据仍 200） | 本机测试通过，1120 已构建，整链真实调用待复验 |
| T09 | dts-platform + webapp | 服务编码（D5）：新建时按数据集表名带出（如 `v_svc_contract_subject` → `contract_subject`），可修改；格式“字母或数字开头，可含下划线、点和短横线，2～64 位”（与 dataservice 授权编码规则兼容）；查重不分大小写，提示被哪个 API 占用；编辑时编码不可改，后端拒绝修改。顺带修正：编辑表单原来把描述清空、保存后描述丢失，现在打开编辑时读取详情回填 | DONE（本机） |
| T08 | 文档 | 接入指南补“数据接口”章节（指南由用户维护，先给出修改清单）、运维手册、S110 ADR-5 状态更新 | 运维手册、ADR-5 已更新；指南修改清单见下，指南正文待用户修改 |

## 验收

1. 同一个外部应用令牌：调主数据 200；未授权的数据 API 403；授权后调数据 API 200，返回真实数据、不含 SQL。
2. 应用设最高密级“内部”：密级为“秘密”的接口不能勾选；数据集带密级列时只返回内部及以下的行。不设最高密级时不按密级拦截。
3. 旧入口 `/platform/openapi/<编码>`：410，提示新地址；个人令牌调新入口：401 `TOKEN_INVALID`。
4. 停 dts-platform：主数据接口仍 200；数据接口 503。
5. 数据 API 管理页：没有方法/QPS/日调用；“试查”返回真实前 10 行；操作列不出现横向滚动。
6. 调用统计、审计只在外部应用一处，分类“外部应用”。

## 风险与边界

- 现场若已有第三方使用旧入口或个人令牌，升级后立即失效（D3 已确认直接停用）。升级说明须写明。
- 不迁移旧个人令牌，也不自动为旧调用方建外部应用；改由管理员按新流程登记。
- 数据 API 依赖 platform 在线（查询在 platform 执行）；这是有意保留的边界，主数据接口的“admin 停机可用”不受影响。
- 接口级 QPS/日调用列在库中保留不再使用（不做删列迁移）。

## 实现说明（2026-11-17）

| 项 | 做法 |
|---|---|
| 服务间凭据 | 新增 `DTS_DATASERVICE_TO_PLATFORM_TOKEN`（与 `DTS_DATASERVICE_TO_ADMIN_TOKEN` 同样的成对凭据）：platform `trusted-services.dts-dataservice` 与 dataservice `dts.dataservice.platform.service-token` 读同一个键；`init.sh` 新装时生成并参与重复检查。compose 中两边都是可选（`:-`），缺失时只有数据接口返回 503、授权页提示目录不可用，主数据接口不受影响。 |
| platform 放行范围 | `service:dts-dataservice` 只能访问 `GET /api/internal/data-api/v1/catalog` 和 `POST /api/internal/data-api/v1/<编码>/query|batch`。 |
| 目录密级 | 目录接口按 `PUBLIC/INTERNAL/SECRET/CONFIDENTIAL` 返回接口密级（无法识别时为空）；dataservice 用 dts-common `SecurityLevelCatalog` 比较，不另写一套。 |
| 授权校验 | 只对**新增**的数据接口授权查 platform 目录（必须已发布、密级不高于应用最高密级）；已有授权保留或取消不查目录，所以 platform 停机时仍可取消授权。之后调低应用最高密级不回头校验已有授权，调用时由 platform 拒绝（403 `LEVEL_NOT_ALLOWED`）。 |
| 审计 | 数据接口调用记为新动作 `OPEN_DATA_QUERY`（第三方调用数据接口），与 `OPEN_MDM_QUERY` 同属“外部应用”模块、同一机器操作人 `_system:open-api`；admin 新增 changelog `20261117_02_dataservice_open_data_audit.xml` 并放行该动作。 |
| 新错误码 | `LEVEL_NOT_ALLOWED`（403，接口密级高于应用允许的最高密级）、`API_NOT_READY`（409，接口未绑定数据集或无返回字段）；其余沿用接入指南 §6。 |
| 试查 | “数据 API 管理”的试查走真实查询（任意状态，前 10 行，按当前登录人最高密级，不计入调用统计）；发布前必须绑定数据集并有返回字段，未指定返回字段时默认取数据集全部字段。 |
| XML | 单条查询 `Accept: application/xml` 返回与旧入口相同的 `<response><rows><row><col name=…>` 结构，UTF-8；批量只返回 JSON。 |

### 本机验证（2026-11-17，未提交前工作区）

| 范围 | 结果 |
|---|---|
| dts-platform 相关单测（查询服务、目录、410、服务认证过滤器等 55 个） | PASS |
| dts-platform web/security/services 包切片 578 个 | 4 失败 + 34 错误，与干净基线 225832c19 同一批测试结果完全一致（WebMvc 切片缺 `DbtImplementationDraftRejectionAudit` bean 等），非本次引入 |
| dts-dataservice 全部单测 73 个 | PASS |
| dts-dataservice `DataservicePostgresIT`（本机 postgres:17.6，含 Liquibase 新列、同一令牌调主数据与数据接口、密级上限、platform 不可用 503、审计 `OPEN_DATA_QUERY`） | PASS（3） |
| dts-admin 审计接收相关 29 个 | PASS |
| webapp `tsc --noEmit`、external-apps vitest 20 个、`ServiceCenter.sprint45-actions` node:test 3 个 | PASS |
| T09（2026-11-18）：`ApiCatalogServiceTest` 4 个（格式、查重不分大小写、编辑不能改编码）、`PlatformAuditObservedCoverageTest` 85 个；webapp `tsc --noEmit`、`ApiServicesPage.test.ts` 2 个、`ServiceCenter.sprint45-actions` node:test | PASS |

后续正式镜像、历史运行检查与待验收场景见 [F6～F8 交付状态](../../it/README.md#f6f8-交付状态)。

### 升级注意

1. 现场 `.env` 需新增 `DTS_DATASERVICE_TO_PLATFORM_TOKEN=<随机值>`（升级工具只补源 `.env` 中缺的键时，确认该键已带入）；platform 与 dataservice 都要重建。
2. 旧入口 `/platform/openapi/<编码>` 与个人令牌升级后立即失效（D3）；第三方须改为在“共享交换 → 外部应用”登记并使用 `/openapi/data/v1/<编码>`。
3. T09 只检查新建的编码；已有编码即使不符合新格式也保持原样（改编码会让对外地址失效），需要换编码时新建 API 并下线原 API。
4. dataservice 新增 Liquibase `20261117_01_external_app_max_level`，admin 新增 `20261117_02_dataservice_open_data_audit`，均为加列/加字典，无数据迁移。

### 接入指南修改清单（指南由用户维护）

1. 新增“数据接口”章节：`POST https://<api 域名>/openapi/data/v1/<编码>`，批量 `/batch`（数组，最多 50 条）；请求体 `filters`（字段=值，或值数组）、`limit`（默认 100，最大 5000）、`offset`、`sorted`；返回 `{status,code,message,data:{code,name,headers,rows,rowCount,maskedColumns}}`；`Accept: application/xml` 可取 XML。
2. 授权编码：主数据 `mdm.depts`、`mdm.users`；数据接口 `data.<编码>`；同一个应用令牌通用。
3. 错误码表补 `LEVEL_NOT_ALLOWED`（403）、`API_NOT_READY`（409）；说明数据接口在 DTS 平台维护期间可能返回 503，主数据接口不受影响。
4. 说明旧入口 `/platform/openapi/<编码>` 已停用（410）。
