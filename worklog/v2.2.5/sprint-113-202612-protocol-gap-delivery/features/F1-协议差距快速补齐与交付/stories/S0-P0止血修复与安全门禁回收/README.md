# S0：P0 止血修复与安全门禁回收

- **归属**：[F1 协议差距快速补齐与交付](../../README.md)（消化原 `v2.2.4/sprint-109/F1` 的 `S0` + `S5/T02–T04` + `S6/T06–T07`）
- **编码波次**：**Wave 0（P0 立即止血）**
- **状态**：`STAGE1_DONE（基线 origin/v2.2.5 @ 83ef41ca3，阶段 1 源码/本机测试/文档已完成；阶段 2–4 远程构建、部署与现场验收 PENDING）`
- **涉及协议条款**：`2.3.2.4-5`（PDF p.7，GAP-14）、`2.3.2.10-1`（PDF p.10，GAP-23）、`2.4.1-1`（`PG-089` 清单校验）

## 场景与极简原则

优先清零已核实的 P0 研发缺陷、默认放宽门禁与 Keycloak 安全配置缺失，不额外扩建复杂配置平台；全部编码收口至 Feature 级统一测试（原则三）。

## Task 清单

| Task | 原事项 / Jira | 协议条款 | 内容 | 状态 |
|---|---|---|---|---|
| [T01](T01-修复成功销毁生命周期统计缺陷.md) | `PG-035` / [S10DC-281](https://jira.yuzhicloud.com/browse/S10DC-281) | `2.3.2.4-5` (p.7) | 修复成功销毁状态 `SUCCEEDED` vs `SUCCESS` 不匹配导致统计恒为 0 | STAGE1_DONE（待阶段2-4正式验证） |
| [T02](T02-修复共享数据量与部门统计缺陷.md) | `PG-034` / [S10DC-280](https://jira.yuzhicloud.com/browse/S10DC-280) | `2.3.2.4-5` (p.7) | 修复共享数据量硬编码 `null` 及按部门筛选归零缺陷 | STAGE1_DONE（联动 S5/T02 补数据量） |
| [T03](T03-回收默认审批与质量放行门禁.md) | `PG-033` / [S10DC-279](https://jira.yuzhicloud.com/browse/S10DC-279) | `2.3.2.4-5` (p.7) | 生产默认收回 `governance.relaxed=false` 与 `publication.quality-bypass=false`，补齐创建/使用/归档门禁闭环 | IN_PROGRESS（P0 二轮复核复开 · GAP-14） |
| [T04](T04-配置Keycloak口令策略与防爆破保护.md) | `PG-061` / [S10DC-307](https://jira.yuzhicloud.com/browse/S10DC-307)；`PG-062` / [S10DC-308](https://jira.yuzhicloud.com/browse/S10DC-308) | `2.3.2.10-1` (p.10) | 补齐 Keycloak 口令复杂度、防爆破脚本配置及管理端严格阈值校验与 fail-closed 回读 | IN_PROGRESS（P0 二轮复核复开 · GAP-23） |
| [T05](T05-刷新交付清单哈希与v225验证基线.md) | `PG-089` / [S10DC-335](https://jira.yuzhicloud.com/browse/S10DC-335) | `2.4.1-1` (p.13) | 刷新 `delivery-manifest.json` 2 处哈希偏差与清单校验脚本 | STAGE1_DONE（待阶段2-4正式验证） |

## 2026-12-02 二轮复核差距与整改方案（基线 4f6238c41）

- **P0 复开项**：
  - **T03（GAP-14）**：`v2.2.5 @ 4f6238c41` 已收回默认 `relaxed=false` 与 `quality-bypass=false`，但核验发现 3 处审批门禁旁路（数据集创建/导入未消费 `"CREATE"` 审批凭证、维护角色豁免逐用户授权校验、归档未联动停权与写入生命周期事件），按 State-Pull 极简原则补齐闭环。
  - **T04（GAP-23）**：核验发现口令策略仅做子串匹配（`length(1)` 可误判合规）、缺漏 `passwordHistory` 与 4 项防爆破阈值校验，且 `PUT` 回读为空时回退本地请求体误报 `compliant=true`，需改为正则数值解析与 fail-closed 回读。
- **Stage 1 已完成项**：`T01`、`T05` 已完成 Stage 1 源码修复，转入阶段 2–4 正式构建部署与页面验收；`T02` 原共享统计缺陷已修复，常规生命周期事件仍写 `data_volume=null` 的遗留点联动 `V225-F1/S5/T02` 收口。
