# S0：P0 止血修复与安全门禁回收

- **归属**：[F1 协议差距快速补齐与交付](../../README.md)（消化原 `v2.2.4/sprint-109/F1` 的 `S0` + `S5/T02–T04` + `S6/T06–T07`）
- **编码波次**：**Wave 0（P0 立即止血）**
- **状态**：DRAFT
- **涉及协议条款**：`2.3.2.4-5`（PDF p.7，GAP-14）、`2.3.2.10-1`（PDF p.10，GAP-23）、`2.4.1-1`（`PG-089` 清单校验）

## 场景与极简原则

优先清零已核实的 P0 研发缺陷、默认放宽门禁与 Keycloak 安全配置缺失，不额外扩建复杂配置平台；全部编码收口至 Feature 级统一测试（原则三）。

## Task 清单

| Task | 原事项 / Jira | 协议条款 | 内容 | 状态 |
|---|---|---|---|---|
| [T01](T01-修复成功销毁生命周期统计缺陷.md) | `PG-035` / [S10DC-281](https://jira.yuzhicloud.com/browse/S10DC-281) | `2.3.2.4-5` (p.7) | 修复成功销毁状态 `SUCCEEDED` vs `SUCCESS` 不匹配导致统计恒为 0 | DRAFT |
| [T02](T02-修复共享数据量与部门统计缺陷.md) | `PG-034` / [S10DC-280](https://jira.yuzhicloud.com/browse/S10DC-280) | `2.3.2.4-5` (p.7) | 修复共享数据量硬编码 `null` 及按部门筛选归零缺陷 | DRAFT |
| [T03](T03-回收默认审批与质量放行门禁.md) | `PG-033` / [S10DC-279](https://jira.yuzhicloud.com/browse/S10DC-279) | `2.3.2.4-5` (p.7) | 生产默认收回 `governance.relaxed=false` 与 `publication.quality-bypass=false` | DRAFT |
| [T04](T04-配置Keycloak口令策略与防爆破保护.md) | `PG-061` / [S10DC-307](https://jira.yuzhicloud.com/browse/S10DC-307)；`PG-062` / [S10DC-308](https://jira.yuzhicloud.com/browse/S10DC-308) | `2.3.2.10-1` (p.10) | 补齐 Keycloak 口令复杂度、防爆破脚本配置及管理端极简策略展示/解锁 | DRAFT |
| [T05](T05-刷新交付清单哈希与v225验证基线.md) | `PG-089` / [S10DC-335](https://jira.yuzhicloud.com/browse/S10DC-335) | `2.4.1-1` (p.13) | 刷新 `delivery-manifest.json` 2 处哈希偏差与清单校验脚本 | DRAFT |
