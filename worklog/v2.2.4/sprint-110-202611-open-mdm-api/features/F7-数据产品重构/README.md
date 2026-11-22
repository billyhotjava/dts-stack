# F7：数据产品重构

**优先级**：P1
**状态**：IN_PROGRESS（2026-11-18 T01～T06 代码与本机测试完成；1120 已构建正式镜像；84.99 有后续首版运行记录，完整页面验收待完成）
**来源**：2026-11-18 用户检查“数据资产 → 数据产品”页面（截图：卡片上显示 INTERNAL / BUILDING / PRIVATE 原始代码、成员是一串 UUID、“申请”“查看消费”“查看审计”“合同”点了没有实际内容），要求评估原型状态并重构；用户同意按评估建议实施。

后续：按产品批量发布与共享见 [F8](../F8-数据产品发布与共享/README.md)。

## 现状（重构前）

| 项 | 事实 | 证据 |
|---|---|---|
| 两套实现 | “数据产品”菜单 → `/catalog/data-products`（`catalog_data_product` 单表）；“数据推送”菜单 → `/services/products`（`svc_data_product` + `_dataset` + `_version`，手填 JSON，后端没有任何推送逻辑） | `portal-menu-seed.json:586-601`；`DataProductService.java` |
| 数据量 | 84.99：`catalog_data_product` 1 条（test，3 个成员均为 `catalog_dataset` id）；`svc_data_product` 0 条；25.38 SSH 不通未核对 | 2026-11-18 只读查询 |
| 成员 | 以换行文本存在 `dataset_ids` / `indicator_codes`；下拉框允许随手输入任意字符串；页面直接显示 id | 原 `DataProductsPage.tsx` `mode="tags"` |
| 密级 | 选项含平台标准里没有的“敏感 SENSITIVE”；且是发布前置条件，与“密级可选、不阻断”的决定相反 | 原 `CLASSIFICATION_OPTIONS`、`resolveProductReadiness` |
| 负责部门 | 自由文本，不用 dts-admin 部门 | 原表单 `Input` |
| 发布/下线 | 只是打开编辑框预填状态；就绪只在前端判断，后端任意状态照存 | 原 `openStatusEdit`、`CatalogDataProductResource.update` |
| 申请/查看消费/查看审计 | 跳转的目标页都不读 `productId`，等于空跳 | `DatasetAccessApprovalPage`、`PermissionAuditPage`、工作台只显示一行“数据产品：<id>” |
| 生命周期/可见性 | 与发布状态重复；可见性存了没有任何地方使用 | 全仓搜索 |

## 决定（2026-11-18，用户同意按建议实施）

| 编号 | 问题 | 决定 |
|---|---|---|
| D1 | 保留哪一套 | 保留“数据产品”菜单和 `catalog_data_product`（已接入资产目录与密级迁移）；“数据推送”见 D5 |
| D2 | 发布条件 | 只要求至少一个成员资产；核心指标、负责部门、刷新 SLA、密级都不拦发布 |
| D3 | 按产品授权 | 不增加；外部应用仍按单个数据 API 授权，产品页只展示 |
| D4 | “申请”“合同”“查看消费”“查看审计” | 去掉。消费情况放到详情的“对外接口”页签（真实数据 API、对外地址、已授权应用、近 7 天调用）；没有按产品过滤的审计查询，不放审计入口 |
| D5 | “数据推送”菜单（`/services/products`） | 删除（用户 2026-11-18 确认）。它只是手填 JSON 的原型，没有任何推送逻辑，84.99 上 0 条数据；对外提供数据走 F6 的外部应用和数据 API |

## 做法

- **成员**：新表 `catalog_data_product_member(product_id, asset_type, asset_key, ref_id, sort_order)`，按统一资产标识（A3）锚定，`ref_id` 是资产目录 id 或指标 id，用来显示当前名称和跳转。新增成员时用资产目录的 `getAsset`（与资产详情同一套可见性）取 `asset_type/asset_key`；已有成员保存时不重新解析，所以资产被删除或当前人看不到时不影响编辑，页面显示“已删除或无权查看的资产”。
- **旧数据迁移**：Liquibase `20261118_02_catalog_data_product_member.xml` 建表后用 `CatalogDataProductMemberBackfill`（Java customChange）把旧文本迁成成员行。资产键调用 `CatalogAssetContractMapper.legacyAssetKey / openMetadataAssetKey`（新公开的两个方法，内部就是资产合同原有的算法），不另写一套；匹配不到的值只记日志不迁移。旧列 `dataset_ids`、`indicator_codes`、`lifecycle_status`、`visibility`、`consumer_entry` 保留不再读写，回滚旧镜像仍能启动。
- **后端接口**（`/api/catalog/data-products`）：列表（关键词、状态、分页，带成员计数）、详情（成员名称与可见性、成员最高密级（参考）、成员数据集上的数据 API 与对外地址）、新建、编辑（编码创建后不能改）、`POST /{id}/publish`、`POST /{id}/offline`、删除（已发布须先下线）。密级可空，填了必须是四个标准级别之一（`SecurityLevelCatalog`）。发布/下线的审计沿用 `CATALOG_DATA_PRODUCT_UPDATE`，附带新状态，不新增审计动作。
- **资产目录**：`CatalogAssetDirectoryReadAdapter` 的数据产品行改用 `status`，不再读 `lifecycle_status`。
- **dataservice**：新增只读 `GET /dataservice/api/api-usage?codes=data.x,…&days=7`，返回每个接口的已授权应用和调用合计；在管理过滤器之后，只有所级管理员能看。
- **删除“数据推送”（T06）**：
  - dts-admin：新增 Liquibase `20261118_01_retire_data_push_menu.xml`，按名称 `sys.nav.portal.serviceOutbound` 或地址 `/services/products` 把已有菜单软删除（`deleted = TRUE`），角色绑定保留，回滚可恢复；菜单种子和角色默认菜单去掉这一项（种子同步只补不删，所以必须靠这条迁移）。
  - dts-platform：删除 `/api/services/products` 接口、`DataProductService`、DTO、`SvcDataProduct*` 实体与仓库、`DataProductsResourceIT`。表 `svc_data_product`、`svc_data_product_dataset`、`svc_data_product_version` 保留不删（密级迁移的候选表清单仍列着它，空表不影响），以后确认不回滚再清理。
  - webapp：删除 `pages/services/DataProductsPage.tsx`、`api/services/dataProductsService.ts` 和动态路由里的 `/services/products`；未挂路由的 `BusinessConsumptionPage` 里“数据产品”卡片改指 `/catalog/data-products`。旧地址收藏不再可用，不做跳转。
  - 审计字典里旧的 `SERVICE_PRODUCT_*`、`SVC_DATAPRODUCT_READ` 保留，用来显示历史审计记录。
- **页面**：卡片改为 `CompactTable` + 详情抽屉（基本信息 / 成员 / 对外接口），菜单、路由不变。成员从资产目录、指标列表远程搜索选择；负责部门从部门目录选；密级、状态全部中文。

## Task

| ID | 模块 | 内容 | 状态 |
|---|---|---|---|
| T01 | dts-platform | 成员表、旧文本迁移（customChange）、实体去掉原型字段 | DONE（本机） |
| T02 | dts-platform | 产品服务与接口：校验、发布/下线、删除限制、详情（成员、数据 API） | DONE（本机） |
| T03 | dts-dataservice | 按接口查已授权应用和调用合计 | DONE（本机） |
| T04 | webapp | 列表 + 详情抽屉 + 表单；去掉空跳按钮；更新源码契约测试 | DONE（本机） |
| T05 | 验证 | 本机单测、Postgres 集成测试、前端类型检查与组件测试；84.99 构建部署和页面走查 | 本机测试通过，1120 已构建；见 [F6～F8 交付状态](../../it/README.md#f6f8-交付状态) |
| T06 | 菜单 | 删除“数据推送”菜单（`/services/products`）及其页面、接口、实体 | DONE（本机） |

## 本机验证（2026-11-18）

| 范围 | 结果 |
|---|---|
| `CatalogDataProductServiceTest`（10）、`CatalogDataProductMemberBackfillPostgresIT`（3，postgres:17.6，含旧文本迁移、同一资产去重、级联删除） | PASS |
| 资产目录、标签权限、资产合同、密级迁移、数据 API 目录相关 48 个 | 46 PASS；`CatalogAssetDirectoryReadAdapterTest.listsOnlyPublishedOrServedModels…` 与 `CatalogAssetTagPermissionIdentityResolverIT` 2 个失败，在未改动的 HEAD `9a3b30efc` 上同样失败，与本次无关 |
| `PlatformAuditObservedCoverageTest`（85） | PASS |
| dts-dataservice 单测 73、`DataservicePostgresIT` 3（含新查询） | PASS |
| webapp `tsc --noEmit`、vitest（数据产品 2 + 外部应用 20）、biome | PASS |
| 源码契约 node:test（数据产品页 5、Sprint45/49 相关） | 本次涉及的全部 PASS；另 2 个（资产目录表格、工作台）在 HEAD 上同样失败 |
| T06：dts-admin 菜单相关测试 170 个（含新增 `DataPushMenuRetirementLiquibaseTest`：只软删除数据推送、不动“数据产品”、回滚恢复、角色绑定保留；种子哈希契约测试按 S10DC-199 的做法反推这次删除） | PASS |
| T06：platform `PlatformAuditObservedCoverageTest`（85）、`CatalogDataProductServiceTest`、密级迁移 IT 等 | PASS |
| T06：webapp `tsc --noEmit`、服务中心/交付旅程/业务消费源码契约 node:test 10、`GovernanceServiceLabels` 与数据产品 vitest 5 | PASS |

## 升级注意

- platform 新增 Liquibase `20261118_02`：建表并迁移旧成员文本，不删旧列。匹配不到资产或指标的旧值会在 platform 启动日志里以 `catalog_data_product members not migrated` 列出，需要人工在页面重新选择。
- 原型字段（生命周期、可见性、消费入口）不再显示；原来手填的“消费入口”网址不迁移。
- dts-admin 新增 Liquibase `20261118_01`：软删除“数据推送”菜单。
- 需重建 admin、platform、dataservice、webapp（F6 同样涉及这四个）。
