# S8：开放数据服务扩展与 CSV 交换

- **归属**：[F1 协议差距快速补齐与交付](../../README.md)（消化迁移自原 `v2.2.4/sprint-109/F1/S8`）
- **编码波次**：**Wave 1（T01 快赢）+ Wave 2（T02–T04 核心扩展）**
- **状态**：DRAFT
- **涉及协议条款**：`2.3.2.7-2`（PDF p.8，GAP-19）

## 场景与现状消化

- **Sprint 110 已建成统一网关底座**：独立服务 `dts-dataservice` 已承接全部 `/openapi/**` 外部调用（外部应用令牌、CIDR 白名单、授权、QPS 限流、最高密级门禁、审计补送）。
- **协议 4 项真实硬缺口**：
  1. `OpenDataResource` 仅支持 JSON 与单条 `SimpleXml`，不支持 **CSV** 格式交换（`PG-049`）；
  2. 缺少内置 **元数据查询** 开放接口（`PG-046`）；
  3. 缺少内置 **数据字典查询** 开放接口（`PG-048`）；
  4. 缺少白名单受控 **数据更新** 开放接口（`PG-047`）。

## 本期编码 Task

| Task | 原事项 / Jira | 波次 | 协议条款 | 内容 | 状态 |
|---|---|---|---|---|---|
| [T01](T01-开放数据接口支持CSV格式与XML加固.md) | `PG-049` / [S10DC-295](https://jira.yuzhicloud.com/browse/S10DC-295) | Wave 1 | `2.3.2.7-2` (p.8) | `OpenDataResource` 支持 RFC4180 CSV 流式输出、XML 加固与前端多格式试调 | DRAFT |
| [T02](T02-新增受控元数据查询开放接口.md) | `PG-046` / [S10DC-292](https://jira.yuzhicloud.com/browse/S10DC-292) | Wave 2 | `2.3.2.7-2` (p.8) | 新增 `/openapi/metadata/v1/assets*` 受控元数据查询开放接口 | DRAFT |
| [T03](T03-新增受控数据字典查询开放接口.md) | `PG-048` / [S10DC-294](https://jira.yuzhicloud.com/browse/S10DC-294) | Wave 2 | `2.3.2.7-2` (p.8) | 新增 `/openapi/dict/v1/codes*` 受控数据字典/公共码表查询开放接口 | DRAFT |
| [T04](T04-新增白名单受控数据更新开放接口.md) | `PG-047` / [S10DC-293](https://jira.yuzhicloud.com/browse/S10DC-293) | Wave 2 | `2.3.2.7-2` (p.8) | 新增默认关闭的白名单受控写入接口 `POST /openapi/data/v1/{code}/write` | DRAFT |

## 保留追溯项

`PG-112` (`S10DC-358` 第三方实际联调，归 `S12/T02`)、`PG-128` (`S10DC-374` 统一查询与即席查询，已具备待正式验收)。
