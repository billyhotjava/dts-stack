# F3：外部应用接入控制

**优先级**：P0
**状态**：IN_PROGRESS（T01～T03 完成；T04 走查第 1～7 步已在 84.99 通过，四态截图和 Chrome 95 回归未做）

## 目标

DTS 管理员能为每个第三方系统建立"外部应用"，并完成以下配置：

- 发放和作废令牌；
- 勾选可调用的接口；
- 登记服务器 IP；
- 可选设置每秒上限（默认不限制，ADR-11）。

对外调用逐项检查这些设置，不通过时按接入指南第 6 节返回错误；每次调用都留有审计记录。

## 契约定义

### 数据（`dts_dataservice` 库）

```
ds_external_app(id uuid pk, app_code varchar(64) uk, app_name varchar(128), owner_unit varchar(128),
                contact varchar(128), status varchar(16) /*ACTIVE|DISABLED*/, qps_limit int /*null=不限制*/,
                remark varchar(512), created_by, created_at, updated_by, updated_at)
ds_app_token(id uuid pk, app_id fk, token_sha256 char(64) uk, token_hint varchar(16), expires_at timestamptz,
             revoked boolean, revoked_at, created_by, created_at)
ds_app_ip_allow(id uuid pk, app_id fk, cidr varchar(64), uk(app_id, cidr))
ds_app_api_grant(app_id fk, api_code varchar(64) /*mdm.depts|mdm.users*/, pk(app_id, api_code))
ds_call_counter_daily(app_id, api_code, day date, calls bigint, denied bigint, pk(app_id, api_code, day))
```

令牌只存 SHA-256 摘要和末 4 位提示（D6）；明文只在发放时返回一次。

### 管理 API（dataservice，路由 `/dataservice/api/**`）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET/POST | `/apps` | 列表（分页）/ 新建 |
| GET/PUT | `/apps/{id}` | 详情 / 修改（名称、联系人、状态、每秒上限，留空为不限制） |
| POST | `/apps/{id}/tokens` | 发放令牌，body `{ttlDays}`；响应 `{id, token(明文，仅此一次), tokenHint, expiresAt}` |
| POST | `/apps/{id}/tokens/{tokenId}/revoke` | 作废令牌 |
| PUT | `/apps/{id}/grants` | body `{apiCodes:["mdm.depts","mdm.users"]}` |
| PUT | `/apps/{id}/ips` | body `{cidrs:["10.1.2.3/32"]}`；校验 CIDR 格式，禁止 `0.0.0.0/0` |
| GET | `/apps/{id}/stats?days=7` | 每天的调用和拒绝次数 |

认证：复用 DTS 统一登录（`dts-system`），经 Traefik `platform-forward-auth`，dataservice 读取 `X-DTS-User`、`X-DTS-Roles`、`X-DTS-Permissions`（ADR-10）。缺少 `X-DTS-User` 时返回 401。

权限：当前权限矩阵只有 `read/write/export` 粒度（D4，已知缺口）。管理操作要求所级管理员（`ROLE_INST_DATA_OWNER` 所级数据管理员、`ROLE_INST_LEADER` 所级领导、`ROLE_OP_ADMIN`、`ROLE_ADMIN`，与平台 `INSTITUTE_PRIVILEGED_ROLES` 相同）（Q7，2026-11-17 更正），前端页签和 dataservice 管理接口用同一组角色。

### 对外调用检查顺序（F3/T02）

| 顺序 | 检查 | 不通过时 |
|---|---|---|
| 1 | 令牌存在、未作废、未过期，所属应用为 ACTIVE | 401 `TOKEN_INVALID` |
| 2 | 客户端 IP（`IpAddressUtils.resolveClientIp`，D3）在应用 CIDR 内 | 403 `IP_NOT_ALLOWED` |
| 3 | 应用已授权该接口 | 403 `API_NOT_AUTHORIZED` |
| 4 | 应用设置了每秒上限时，按应用用内存令牌桶检查；未设置则跳过 | 429 `RATE_LIMITED` |

调用次数无论成功与否都计入 `ds_call_counter_daily`，只用于统计，不做拦截。

## UI/UX 规格

- **入口**（Q1 已确认）：在现有"数据服务中心 → 访问令牌"页（`TokensPage.tsx`）中增加"外部应用"页签，不新增菜单。
- **布局**：

```
┌ 数据服务中心 / 访问令牌 ───────────────────────────────┐
│ [我的令牌] [外部应用]                                   │
│ ┌ 工具栏：搜索应用 | 状态筛选 | [新建外部应用] ────────┐ │
│ │ 应用名称 | 编码 | 负责人 | 已授权接口 | IP 数 | 状态 | 今日调用 | 操作 │
│ └──────────────────────────────────────────────────────┘ │
│ 操作：详情（抽屉：基本信息 / 令牌 / 接口授权 / IP / 调用统计） │
└─────────────────────────────────────────────────────────┘
```

- **四态**：
  - 空：显示"还没有外部应用"，并提供"新建"按钮；
  - 加载：表格骨架屏；
  - 错误：显示错误提示和重试按钮，若 dataservice 不可达，写明"数据服务暂不可用"；
  - 成功：显示列表。
- **关键交互**：
  - 发放令牌后弹窗只显示一次明文，提供复制按钮，并写明"关闭后无法再次查看"；
  - 作废令牌需二次确认；
  - 修改 IP 时逐行校验格式。
- **走查**：
  1. 进入"数据服务中心 → 访问令牌 → 外部应用"；
  2. 点击"新建外部应用"，填写名称、编码、负责人，保存；
  3. 在详情抽屉"接口授权"中勾选"组织和部门""用户"；
  4. 在"IP"中填写 `10.x.x.x/32`；
  5. 在"令牌"中点击"发放"，有效期选 365 天，复制明文；
  6. 用 curl 调用 `/openapi/mdm/v1/depts`，得到 200；
  7. 回到"调用统计"，看到 1 次调用。
- **兼容**：Chrome 95 下可用（dts-chrome95-regression）。

## Task 列表

| ID | Task | 优先级 | 状态 | 依赖 |
|---|---|---|---|---|
| [T01](T01-应用令牌授权数据与管理接口.md) | 应用、令牌、授权数据与管理接口 | P0 | READY | F2/T01 |
| [T02](T02-调用认证限流与错误码.md) | 调用认证、IP、授权、可选上限与错误码 | P0 | READY | F3/T01 的表结构 |
| [T03](T03-审计待发送表与补送.md) | 审计待发送表与补送 | P0 | READY | F1/T03、F2/T01 |
| [T04](T04-外部应用管理页面.md) | 外部应用管理页面 | P0 | READY | F3/T01 |

## Definition of Ready

- [x] 契约已钉死
- [x] 竖切片已画通
- [x] UI 落点已确认（Q1）
- [x] 管理端认证已确认（ADR-10）
- [x] 验收可验证

## 完成标准

- [ ] 检查顺序中的 4 项各有测试；管理页面走查截图（四态）记入 `it/`。
