# F5/S2：平台屏级跨部门授权与范围契约

归属：[F5 大屏数据权限与跨部门快速授权](../../README.md)；状态：**READY**；负责人/估算：待确认。

## 使用场景与验收

`dts-platform`、`dts-admin` 与 `dts-analytics` 提供统一的服务端授权与范围计算底座：解除权限管理对大屏 `isOwner` 的硬限制，支持所级领导/所级管理员/部门领导按角色边界为**用户（`USER`）或角色（`ROLE`）**在单块或多块大屏上配置 `extraDeptCodes`；查询时精确合并 `本人 deptCode ∪ USER 获授部门 ∪ ROLE 获授部门`，且不再对未定级数据集做密级阻断。

## 设计

详见 [统一设计定稿 §2、§4](../../assets/permission-ui-and-design.md)。修改前对涉及类/方法逐一执行 GitNexus `impact` 分析。

## Task

| Task | 类型与产出 | 状态 |
|---|---|---|
| [T01](T01-屏级额外可看部门存储与转授权校验接口.md) | 后端（`dts-platform` + `dts-analytics`）：`USER`/`ROLE` 屏级额外部门存储、非 Owner 分级授权校验与多屏批量接口 | READY |
| [T02](T02-范围接口合并角色默认范围与获授部门.md) | 后端（`dts-platform` + `dts-admin`）：范围接口精确合并本人、`USER` 与 `ROLE` 获授 `deptCode`，解除可选密级阻断 | READY |
| [T03](T03-人员部门角色变更与撤权失效联动.md) | 后端（跨服务）：人员部门/角色变更撤会话、1 分钟资料核对兜底与屏级撤权 `policyVersion` 联动 | READY |

## 完成标准

跨服务接口与真实数据库集成测试通过；非 Owner 所级/部门领导分级校验、角色继承额外部门、多屏批量幂等合并、撤权缓存失效全部验证通过。
