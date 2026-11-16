# F1：dts-admin 组织人员内部接口

**优先级**：P0
**状态**：IN_PROGRESS（T01、T03 已合入 v2.2.4 并在 84.99 部署；T01 字段内容待带编码主数据实测；T02 待确认）

## 目标

dts-admin 作为组织、人员数据的所有者，提供只在内网可用的 `GET /api/internal/open-mdm/v1/depts|users`。输出字段与《DTS 主数据接口接入指南》完全一致，所有换算规则只在 admin 实现一次。

## 契约定义

| 类型 | 契约 | 关键字段/签名 |
|---|---|---|
| REST（内部） | `GET /api/internal/open-mdm/v1/depts` | 请求头 `X-DTS-Service: dts-dataservice`、`X-DTS-Service-Token`；无查询参数，返回全部状态的全量数据 |
| REST（内部） | `GET /api/internal/open-mdm/v1/users` | 同上 |
| 响应 | `OpenMdmExportResponse` | `{ "version":"v1", "generatedAt":"yyyy-MM-dd HH:mm:ss", "count":Integer, "items":[...] }` |
| 部门 item | `OpenMdmDeptItem` | `diepId, type, deptName, shortName, deptCode, parentCode, status(String), sort, orgCode, createTime, changeTime`，全部 String |
| 用户 item | `OpenMdmUserItem` | `diepId, userCode, userName, status(Integer), sort, securityLevel, orgCode, deptCode, createTime, updateTime, partnerCodes`（**不含 identityCard**，ADR-7） |
| 错误 | 401 未通过服务间认证；503 数据读取失败 | 不返回内部异常信息 |
| 配置 | `DTS_DATASERVICE_TO_ADMIN_TOKEN` | dts-admin 与 dataservice 用同一个变量（admin 作期望值，dataservice 作发送值） |
| 审计字典 | dataservice 新动作登记 | 见 T03 |

字段换算规则（唯一实现位置，见 T01）：

| 字段 | 规则 |
|---|---|
| 部门 `diepId` | V1 固定 `""`（账本 #9） |
| 部门 `status` | 空值按 `"1"` |
| 部门 `parentCode` | 输出院方原始上级代码；没有原始值时用树上的上级代码（账本 #11，见 T02） |
| 部门 `type` | 固定输出 `"部门"`，不读 `mdm_type`（Q4，2026-11-16 用户确认：组织就是部门） |
| `createTime`/`changeTime`/`updateTime` | 取 DTS 记录的创建和最后修改时间，按 `Asia/Shanghai` 格式化为 `yyyy-MM-dd HH:mm:ss` |
| 用户来源 | 账号快照 `admin_keycloak_user`，排除 sysadmin/authadmin/auditadmin/opadmin；院方才有的字段取该账号最近一次成功应用的院方推送明细（`person_import_record`，见 T02） |
| 用户 `userCode` | 院方人员取 `person_code`；本地人员（无 `person_code`）取 DTS 登录账号 |
| 用户 `status` | 取 `mdmEnabled`（1/0），**不取** Keycloak 账号状态（账本 #14）；本地人员同样取 `mdmEnabled`（新建默认 1） |
| 用户 `orgCode` | 按所属部门 `deptCode` 查部门的 `org_code`；查不到时取院方推送明细 `attributes.orgCode` |
| 用户 `sort` | 院方推送明细的 `grade`（院方 sort 存在这里，账本 #12）；本地人员为 `""` |
| 用户 `securityLevel` | 院方人员：院方原值 0/1/2 原样输出，其他值输出 `"0"` 并告警（T02）；院方未给值或本地人员：账号密级 GENERAL/IMPORTANT/CORE → `"0"/"1"/"2"` |
| 用户 `identityCard` | 内部接口不输出，`national_id` 不出 admin（ADR-7）；对外的空字符串由 dataservice 填 |
| 用户 `partnerCodes` | 院方推送明细 `attributes.partnerCodes`：数组用英文逗号拼接；字符串原样输出；空值输出 `""` |
| 用户 `diepId` | 院方推送明细的 `external_id`；本地人员或空值输出 `""` |

## Task 列表

| ID | Task | 优先级 | 状态 | 依赖 |
|---|---|---|---|---|
| [T01](T01-内部导出接口与字段换算.md) | 内部导出接口与字段换算 | P0 | READY | F1/T03 |
| [T02](T02-院方原值保真.md) | 院方原值保真（上级代码、密级原值），并改正人员来源 | P1 | IN_PROGRESS | - |
| [T03](T03-服务间令牌与审计字典登记.md) | dataservice 服务间令牌与审计字典登记 | P0 | READY | - |

## Definition of Ready

- [x] 契约已钉死（上表）
- [x] 竖切片已画通（Sprint README）
- [x] UI 落点：无（内部接口）
- [x] 依赖已就绪：Q4 已确认
- [x] 验收可验证：契约测试 + 共用样例 JSON

## 完成标准

- [ ] 契约测试覆盖院方同步数据、本地新增数据、空值、异常值，全部通过。
- [ ] 无令牌、错误令牌、非 dataservice 服务名分别返回 401。
- [ ] 该路径经 Traefik 从外部访问不到（与 `/api/audit-events` 同样处理）。
