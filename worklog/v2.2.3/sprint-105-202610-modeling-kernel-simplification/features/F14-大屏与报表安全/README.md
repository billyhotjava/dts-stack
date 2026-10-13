# F14：大屏与报表安全

**优先级**：P1；**状态**：DRAFT；**阶段**：P3（权限轨道，方案第三期）
**修订**：2026-10-13（第 1 版）；**源码基线**：`e2a169219`；**负责人/容量**：待安排
**设计依据**：方案第 10 章（10.1 已有规则、10.2 角色与大屏权限、10.3 R1–R7）、第 11 章越级例外、17.3

## 1. 目标

大屏、报表、自助分析卡片由个人创建、按规则共享。本 Feature：

1. 10.1 已有规则（所有者/管理者/查看者三级、大屏密级取上游最高、发布范围、越级、合规策略、分享链接）接入统一底座，结论不变。
2. 按 F10-T01 工作假设落实 R1–R7。
3. 守住第 11 章的唯一例外：越级只作用于该大屏的展示，不传递到查询、导出、下钻和其他大屏（A14）。

## 2. 现状证据

- 判定：`ScreenPermissionService`（554 行）。OWNER/MANAGER/VIEWER 三级；非超级用户都需人员密级 ≥ 大屏密级；大屏或人员无密级 → 拒绝；VIEWER 授权带 `levelOverride` 时可越级。超级用户在当前密级快照下可越过密级，并写 `screen.classification.superuser_override` 审计。
- 授权：`AnalyticsScreenAccess`（`granteeType`/`granteeId` 字符串、`grantedBy` 数字、`levelOverride`）；授予入口 `ScreenOwnershipService`（514 行），`levelOverride` 只对 VIEWER 生效。实体注释仍写"OWNER/MANAGER 本就豁免密级"，与服务现状不符，需更正。
- 合规：`ScreenComplianceService`（492 行）——`watermarkEnabled`、`watermarkText`（默认固定文字 `DTS INTERNAL`）、`exportApprovalRequired`（开启后只有所有者能导出，无审批入口）、`maskingEnabled`/`maskRules`。
- 分享与嵌入：`PublicLinkService`/`AnalyticsPublicLink`（`classification`、`expireAt`、`passwordHash`、`ipAllowlist`、`disabled`）、`EmbedTokenService`。
- 取数与导出：`QueryPermissionService`（384 行）、`QueryExportService`、`ScreenServerRenderExportService`；大屏密级 `AnalyticsScreen.classification`、`manual_classification_floor`、快照字段。

## 3. 需求

| 需求 | 可观察结果 | 验收 |
|---|---|---|
| R1 越级审批制（R1） | 所有者申请、部门领导审批（秘密及以上再经研究所领导）；必须有有效期；越级查看不能导出、不能下钻、强制查看人水印；每次使用审计 | IT-P14-01 |
| R2 导出审批（R2） | 开启"导出需审批"后，查看者发起导出申请，所有者或部门领导审批后单次有效 | IT-P14-02 |
| R3 查看人水印（R3） | 页面、截屏、导出文件水印含查看人姓名或账号、部门、时间 | IT-P14-03 |
| R4 分享链接与嵌入（R4） | 对外分享默认关闭；开启后只允许公开、内部密级大屏；链接必须设有效期；访问者仍需登录并满足发布范围；生成和访问均审计 | IT-P14-04 |
| R5 下钻按查看人（R5） | 汇总图表按大屏密级管控；下钻明细、查看底层数据按查看人自己的数据权限判定 | IT-P14-05 |
| R6 移交、复核与留痕（R6/R7） | 部门领导移交大屏、查看并一键收回本部门共享和越级；发布范围调整记录前后对比和操作人 | IT-P14-06 |

## 4. Task

| ID | 产出 | 类型 / 角色 | 依赖 | 估算 | 状态 |
|---|---|---|---|---|---|
| [T01](T01-越级查看改为审批制R1.md) | 越级申请审批、有效期、使用限制；超级用户越过收口 | 开发 / 前后端 | F11-T03/T05；F13-T03 | L | DRAFT |
| [T02](T02-大屏导出审批R2.md) | 导出申请与单次授权 | 开发 / 前后端 | F11-T05；F13-T04 | M | DRAFT |
| [T03](T03-查看人水印R3.md) | 动态水印组件（页面、截屏、导出） | 开发 / 前后端 | — | S | DRAFT |
| [T04](T04-分享链接与嵌入限制R4.md) | 分享开关、密级上限、有效期、登录要求 | 开发 / 前后端 | F11-T01 | M | DRAFT |
| [T05](T05-下钻与明细按查看人权限R5.md) | 下钻按查看人执行 | 开发 / 后端 | F13-T06 | M | DRAFT |
| [T06](T06-归属移交复核与发布范围留痕R6R7.md) | 大屏移交、复核收回、范围变更审计 | 开发 / 前后端 | F11-T06 | M | DRAFT |

## 5. 完成标准

- [ ] 方案第 18 章"大屏"5 个验收场景全部通过。
- [ ] 越级授权在资产目录、SQL 查询、导出、其他大屏中均不生效（A14）。
- [ ] analytics 不保留第二套角色合并逻辑，判定经 F11 底座。

## 6. 当前状态

NOT_RUN。
