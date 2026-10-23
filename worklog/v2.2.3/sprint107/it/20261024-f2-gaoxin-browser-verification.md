# gaoxin 大屏实际验收（2026-10-24）

用户提供原创建者账号后，继续验证 116.204.84.99 已部署版本。镜像源码仍为 `cdd804cd6046aab63d3ba3b392017f899396ef71`，Image ID `sha256:a854b6797b3e121e7a2a690291234194f23290d62b644741489d11c2d35e03a2`。本轮未修改应用代码、数据库结构、数据源配置或人员/大屏密级。

**结论：部分通过，不能关闭完整大屏数据验收。** 原先全部缺快照导致不可见的阻断已经解除；账号能够查看 6 个旧大屏，2 个的数据请求全部成功，4 个仍有数据或参数问题。另 2 个机密大屏被当前人员密级正常拒绝。

## 方式与范围

实际调用本机 Chrome 154，通过平台真实登录页登录 gaoxin，不注入服务身份、不绕过用户鉴权。验证大屏管理页、6 个可访问大屏预览、2 个机密大屏的拒绝访问、图表查询及设备甘特图交互。没有把 Chrome 154 验收当成 Chrome 95 兼容性验收。

管理接口 `/bi/api/screens` 返回 HTTP 200、6 个大屏，均 `canRead/canEdit/canManage=true`；未捕获未处理的 JavaScript 异常。预览先验证画布，再检查实际 `/bi/api/dataset` 请求，不能仅根据画布可见或页面占位数值判断通过。

## 逐屏结果

| ID | 大屏 | 画布组件数 | 数据请求成功/总数 | 结果 |
|---|---|---:|---:|---|
| 7 | 项目执行 | 38 | 13/13 | 当前默认条件下预览及数据加载通过 |
| 5 | 设备采购项目跟踪驾驶舱 | 28 | 15/15 | 当前默认条件下预览及数据加载通过；甘特图全部收起/全部展开通过 |
| 3 | 辅助余额表_个人维度 | 15 | 0/13 | 缺 `public.biz_dwd_aux_balance_personal`；首次还出现一次连接池关闭 503 和一次查询超时 504 |
| 4 | 项目经费 | 16 | 0/14 | 缺 `public.biz_dwd_project_fund`、`public.biz_ads_project_fund_kpi` |
| 6 | 项目总览 | 56 | 12/20 | 部分查询缺 `public.biz_dws_risk_monthly_v2`、`public.biz_dwd_budget_v2` |
| 8 | 项目执行-三级 | 25 | 10/11 | “近期计划节点列表”返回 `Unsupported parameter(s): dateFrom`，错误码 `REQ_INVALID_ARGUMENT` |
| 1 | 辅助余额大屏 | — | 未发起 | 机密级，明细接口 HTTP 403，属于当前人员密级限制 |
| 2 | 自有资金 | — | 未发起 | 机密级，明细接口 HTTP 403，属于当前人员密级限制 |

上述 6 屏首轮共 86 次数据请求，50 次成功、36 次失败，不把“无脚本异常”写成数据全部通过。指标计算的业务口径正确性、所有筛选组合、发布/导出和 Chrome 95 不在本轮覆盖范围。

## 原因与下一步

### 1. 人员密级

gaoxin 当前登录信息 `person_security_level=GENERAL`、`personnel_level=GENERAL`，Keycloak 只读查询同样为 GENERAL。现有 `SecurityLevelCatalog.maxDataLevelForPersonnel` 明确 GENERAL 可读到 SECRET，IMPORTANT/CORE 可读 CONFIDENTIAL。当前系统页眉“机密”不能代替用户实际人员密级。故 6 个 INTERNAL/SECRET 可见，两个 CONFIDENTIAL 被拒，不能用修改大屏密级或直接授予角色来制造通过；需业务确认其应有人员密级后通过正式管理流程处理。

### 2. 数据表缺失

只读连接 `biadmin`，用 `to_regclass` 核对上表五个被引用的物理表/视图，全部不存在。重新整页加载“辅助余额表_个人维度”后 13 次查询仍为 SQL_INVALID，证明缺表不是瞬时连接错误。接下来需恢复/重建对应数仓模型及其输出，或核对大屏应绑定的原数据源；先验证数据来源和列结构，再验收大屏。不能仅以旧模型元数据可丢弃推断大屏所依赖的物理数据也无需保留。此结果仅针对当前 84.99 演练库，不推断客户现场一定同样缺表。

### 3. 参数绑定

“项目执行-三级”的近期计划组件提交了模板不接受的 dateFrom。后端 `NativeQueryTemplateService.validateParameterWhitelist` 拒绝额外参数，符合现有校验逻辑；需修正该组件/全局变量的参数绑定并回归，不能直接放宽全部 SQL 参数白名单。

### 4. 连接池稳定性（待隔离复现）

首次并发加载捕获 `ANALYSIS_DATASOURCE_UNAVAILABLE`：`HikariDataSource (analytics-db-1) has been closed`，以及一次 30 秒预算的 `ANALYSIS_QUERY_TIMEOUT`。缓存已建立后整页重试，503/504 未重现，仍有确定的缺表 400。

只读审查 `ExternalDatabaseDataSourceRegistry.get`：先 `ConcurrentHashMap.get`，缺失时各自创建连接池，再 `put` 并关闭 previous，整个初始化不是原子的。两个并发首次请求可能互相替换并关闭另一请求刚拿到的池，与所见 503 一致；这是待做隔离并发复现的根因线索，不能仅凭一次错误确认所有超时都由其引起。该类及参数白名单服务均未被本轮补算修复改动。

### 补充观察

在两个 403 预览后仅切换同类预览路由，曾继续显示“预览不可用”；整页重载恢复。后续交互和缺表复查均以整页重载后的记录为准。`ScreenPreviewPage` 的加载成功分支未清理先前 error，是需另行回归的界面状态线索，本轮不修改。

## 证据

`/data/dts-releases/s107-f2-20261024-011905/evidence/gaoxin/`：

- `list.json`、`list.png`：实际用户可见列表及权限标志。
- `summary.json`、`previews.json`：逐屏状态、HTTP 状态、错误码和成功结果行数。
- `preview-1.png` 至 `preview-8.png`：逐屏截图。
- `missing-relations.tsv`：只读物理关系存在性核对。
- `interaction-5-after-reload.json`、`equipment-expanded-after-reload.png`：设备甘特图收起/展开成功。
- `retry-3-after-reload.json`：刷新后仍缺表，未再观察到 503/504。
- `SHA256SUMS`：证据校验。原始截图及返回元数据仅保留于受限目录，没有将业务明细提交到 Git。

完整 T08 仍为未完成；下一步重点是数据依赖、dateFrom 绑定和连接池并发稳定性，随后再做全量大屏验收。
