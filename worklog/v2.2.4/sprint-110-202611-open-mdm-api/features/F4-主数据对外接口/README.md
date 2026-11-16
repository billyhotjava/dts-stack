# F4：主数据快照与对外接口

**优先级**：P0
**状态**：IN_PROGRESS（T01、T03 完成；T02 的 503 和字段内容待补测）

## 目标

dataservice 定时从 dts-admin 拉取组织和人员数据，保存为本地快照；对外接口只读快照。admin 停机时继续提供最后一份数据，恢复后自动更新。

## 契约定义

| 类型 | 契约 | 关键字段/签名 |
|---|---|---|
| 数据 | `ds_mdm_dept_snapshot` | 列与 `OpenMdmDeptItem` 一一对应；pk(dept_code)；idx(org_code)、idx(status) |
| 数据 | `ds_mdm_user_snapshot` | 列与 `OpenMdmUserItem` 一一对应，没有身份证列；pk(user_code)；idx(org_code)、idx(status)。对外输出时 `identityCard` 固定为 `""` |
| 状态 | `ds_snapshot_state` | dataset = `mdm.depts` / `mdm.users`（F2/T01） |
| 对外 REST | `GET /openapi/mdm/v1/depts?status&orgCode`、`/users?status&orgCode`、`/ping` | 响应与接入指南 §4、§5 一致 |
| 响应头 | `X-Data-As-Of: yyyy-MM-dd HH:mm:ss` | 快照对应的生成时间（admin 返回的 `generatedAt`）；新增响应头，不影响已有字段 |
| 配置 | `DTS_DATASERVICE_MDM_SYNC_INTERVAL`（默认 5 分钟） | — |

## Task 列表

| ID | Task | 优先级 | 状态 | 依赖 |
|---|---|---|---|---|
| [T01](T01-快照同步.md) | 快照同步 | P0 | READY | F1/T01 契约、F2/T01 |
| [T02](T02-对外查询接口.md) | 对外查询接口 | P0 | READY | F4/T01、F3/T02 |
| [T03](T03-双端契约测试.md) | 双端契约测试 | P0 | READY | F1/T01 |

## Definition of Ready

- [x] 契约已钉死
- [x] 竖切片已画通
- [x] UI 落点：无（对外接口）；调用统计在 F3/T04
- [x] 依赖：F1 契约已定（Q4 只影响取值，不影响结构）
- [x] 验收可验证

## 完成标准

- [ ] admin、platform 停止期间对外接口照常返回；恢复后 5 分钟内数据更新。
