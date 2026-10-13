# F11：统一授权底座

**优先级**：P0；**状态**：DRAFT；**阶段**：P1（权限轨道）
**修订**：2026-10-13（第 1 版）；**源码基线**：`e2a169219`；**负责人/容量**：待安排
**设计依据**：方案第 3、6、7、12–15 章；S104 F11 架构 §5–7、§9（D01–D07 不改，A12）

> 命名说明：本 Feature 是 **S105 F11**，与 S104 的"F11-权限模型统一与 RBAC 重构"不同。文中提到 S104 的条目一律带"S104"前缀。

## 1. 目标

为 F12–F14 三个领域提供同一套底座，领域 Feature 只写本领域的对象级规则：

1. **当前身份**：platform 全部模块、analytics、后台 worker 都用同一个当前身份（稳定 ID、角色及范围、部门、人员密级、账号状态），每次判定读取当前值（方案原则 5）。
2. **权限点**：按 F10-T02 矩阵落地权限码；菜单由权限点生成，按钮由后端返回的 `allowedActions` 决定（方案第 12 章）。
3. **统一决策**：`evaluate` / `evaluateBatch` / 列表范围约束三种用法，同一套规则；拒绝原因、不可见即不存在、审计（方案第 7、15.2 章）。
4. **后台任务**：人员任务封存发起人并在执行和重试前复核；系统任务只运行已发布部署的版本；数据服务调用方用应用身份（方案第 13 章）。
5. **审批通用约束**：申请人和受益人不能审批、审批人职责当前复核、基于提交版本、重复审批幂等（方案 15.1）。
6. **稳定身份关联**：授权、创建人、所有者改为稳定 ID（方案 4.2）。

## 2. 现状证据

- 首切片组件：`dts-common/security`（`AuthorizationCombiner`、`PermissionCodes`、`ScopedGrant`、`PolicyOutcome`、`PermissionDecision`）；admin `IdentityResolutionService`；platform `ModelingIdentityService`/`ModelingIdentityFilter`、`ModelingAuthorizationService`（101 行，`decideBatch`）；platform 经 `AdminDirectoryGateway` 取目录。只有建模接入。
- 数据目录 `AccessChecker`（365 行）从 JWT 读取 `personnel_level`，缺失时按角色推算（违反原则 5、6）；超级管理员和 `INST_DATA_OWNER` 直接放行。
- analytics 经 `PlatformPermissionClient` 取角色，`AnalyticsUser` 自有用户表；大屏授权 `AnalyticsScreenAccess.granteeId` 为字符串。
- 访问申请 `CatalogDatasetAccessRequest` 同时记录 `requesterId/requesterUsername`、`targetUserId/targetUsername`。

## 3. 需求

| 需求 | 可观察结果 | 验收 |
|---|---|---|
| R1 当前身份 | 撤角色、调岗、停用、调低人员密级后，不刷新页面的下一次操作（建模、目录、大屏）即按新值判定；目录服务不可用时返回"服务暂不可用"且无副作用 | IT-P11-01 |
| R2 菜单与按钮一致 | 同一用户：菜单可见性、按钮可用性、直接调用接口三者结论一致；菜单服务故障时提示"菜单暂不可用"，不显示全部菜单 | IT-P11-02 |
| R3 统一决策 | 列表先过滤再分页计数；批量中任一对象不满足则整批不执行；无权对象提示与"不存在"相同；每次判定有审计 | IT-P11-03 |
| R4 后台任务复核 | 排队期间发起人被撤权，任务执行前被拒绝并审计；系统任务不能编辑、发起新发布或共享 | IT-P11-04 |
| R5 审批约束 | 同一人代办并审批同一申请被拒绝；并发审批只有一次生效 | IT-P11-05 |
| R6 稳定身份 | 账号改名授权不变；删除后新建同名账号不继承任何授权和归属 | IT-P11-06 |

## 4. Task

| ID | 产出 | 类型 / 角色 | 依赖 | 估算 | 状态 |
|---|---|---|---|---|---|
| [T01](T01-当前身份全模块接入.md) | platform、analytics、worker 接入当前身份 | 开发 / 后端 | F10-T04；S104 F11-T07 当前目录契约 | L | DRAFT |
| [T02](T02-权限点注册菜单与allowedActions.md) | 权限码、角色映射、菜单生成、`allowedActions` | 开发 / 前后端 | F10-T02；T01 | L | DRAFT |
| [T03](T03-统一决策入口列表批量与审计.md) | `evaluate`/`evaluateBatch`/范围约束、审计 | 开发 / 后端 | T01、T02 | L | DRAFT |
| [T04](T04-后台任务发起人封存与执行前复核.md) | 人员任务复核、系统任务和应用身份边界 | 开发 / 后端 | T03；F3-T02 | M | DRAFT |
| [T05](T05-授权审批通用约束.md) | 审批职责分离、版本校验、幂等 | 开发 / 后端 | T03 | M | DRAFT |
| [T06](T06-授权与归属改为稳定身份关联.md) | 授权、创建人、所有者迁到稳定 ID | 开发 / 后端+迁移 | T01；F15-T02 | M | DRAFT |

## 5. 完成标准

- [ ] 三个领域的判定都经过 T03 的统一入口；不存在模块自行合并角色的代码路径。
- [ ] 浏览器传入的角色、部门、密级、权限列表不影响任何判定（S104 F11 架构 §2）。
- [ ] 当前身份解析在每个授权边界最多一次远程调用，总预算 2 秒（S104 F11 架构 §9）。
- [ ] PKI 登录链路未改动（核对受控文件）。

## 6. 当前状态

NOT_RUN。
