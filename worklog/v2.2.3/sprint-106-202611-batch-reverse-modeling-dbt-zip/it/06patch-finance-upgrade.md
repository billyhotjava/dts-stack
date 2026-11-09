# 06patch 财务域升级与全量重算

本次目标：保留 06patch 迁入的原始 ODS 数据，以正式财务 dbt 包重算旧四张大屏并建立当前平台真实构建记录，同时接入科研采购合同新屏。PJM 等域后续按同样顺序独立核对，不在本次财务操作中全选。

## 已核实的现场与修复

- 开发/测试/正式构建：鲲鹏 `/opt/prod/s10/v2.2.3`，分支 `v2.2.3`；部署 `/data/dts-stack`。
- 只读基线：预算 ODS 29 行、科研经费 ODS 58 行、合同余额 ODS 18 行、个人余额 ODS 17 行。执行前重新记录行数与原字段校验和，不用测试工作簿覆盖这四张表。
- 九张 DWD/DWS 的字段名均匹配；实际 `etl_time` 为 `timestamp with time zone`，旧导入器错误简化为 `timestamp`。新装环境同样如此（84.99 测试环境 11 个财务模型登记为 `timestamp`，实际表均带时区），不是 06patch 迁移特有的问题。修复后需重新导入正式包，导入更新才会刷新已有模型；仅换镜像不会改已保存的模型。
- 预算、科研经费 ODS 各缺少 `cycle_start`、`cycle_end`，有 STG 视图依赖。`tools/model-import/finance-06patch-expand.sql` 只增加四个可空 `varchar(500)` 字段；不删视图、不补造日期、不重写原始字段。库名和 schema 不写死：从部署目录当前配置取值，用 `psql -v target_db=... -v ods_schema=...` 传入（业务库名见 `.env` 的 `PG_DB_BIADMIN`），未传时整笔中止。
- 使用已提交且校验和一致的正式财务 ZIP（当前 `finance-dbt-model-20261109-r2-integrated.zip`）。登记包的源码 SHA、ZIP SHA256，禁止以目录中的未提交 SQL 代替正式包。

## 执行顺序

1. 进入维护时段，暂停财务接入与调度，取消财务模型的自动等待试算；记录已运行的任务，等待结束后再开始。保留其他域的调度。
2. 使用 PostgreSQL 正式 `pg_dump -Fc` 分别备份 `biadmin` 与 `dts_platform`（角色/权限另用 `pg_dumpall --globals-only`）；两库备份须在财务业务写入停止时完成。保存 SHA256、镜像 ID、模型/方案 ID、当前模型版本、源数据行数及原字段校验和。对依赖查询也保存视图定义。
3. 在隔离数据库验证备份可恢复；演练本 SQL。部署经过提交、测试和正式构建的 platform 交付包，按仓库部署规则确认后发布。镜像完整标签必须来自 `imgversion.conf`，同标签升级保留旧 image ID。
4. 执行已审核的 ODS 扩展 SQL（`-v target_db`、`-v ods_schema` 取现场配置值）。复核原字段数据与行数不变、原 STG 视图可查询。
5. 在“贴源表结构与数据检查”逐表“确认旧表归属”。归属、结构均正确后核对范围并“确认现有数据可用于分析”。已有数据无需再次接入；接管不冒充接入成功。
6. 在原方案中重新导入同一个正式财务 ZIP，走导入更新，保留原模型 ID。导入预览里九张旧 DWD/DWS 的 `etl_time` 显示类型由 `timestamp` 变为 `timestamptz`（字段类型变化，下游模型只作提示），属于预期；新增模型按新建导入。这些模型由离线 dbt 包维护，在平台界面或接口里手工改字段类型会被拒绝（`MODEL_OFFLINE_FIELDS_MAINTAINED`），不能用手工修改代替重新导入。导入后复核模型字段及当前加工版本。
7. 新增 ODS 单独通过正式建表入口创建，在原文件接入流程绑定 `ods_finance_research_contract`，接入新增合同工作簿。确认年份、合同编号映射及五张 ODS 的数据就绪状态。
8. 全域重算走现有 `POST /api/modeling/plans/{planId}/release-candidates/builds` 的正式加工操作，所有请求使用管理员认证与稳定的 `Idempotency-Key`。首次没有候选时 `action=CREATE_CANDIDATE`，`environment` 用现场值，`strategy=WITH_MISSING_UPSTREAMS`，`entries` 明确列出本财务域的模型 ID。若已有候选，按其实际状态走现有取消/替换/重新加工流程，不能强填首建动作。
9. 先取正式加工计划预览，必须无 ODS 归属、结构或数据就绪阻断。复核 scope 只含财务域、所有目标符合已确认的重算范围，再执行。`/structure-builds` 只建空结构并保护旧表；它不是本次替换旧结果的入口。不得用数据库 UPDATE 伪造构建成功或关系证据。
10. 等待真实 dbt 构建、测试和物理关系核验完成；依照原发布流程完成发布。核对模型、加工版本和运行 ID，不把“请求已接受”当作完成。依赖复用不得携带与当前版本不匹配的旧关系证据。

正式构建请求体示意（ID、environment、action 均必须来自本次现场预览）：

```json
{
  "action": "CREATE_CANDIDATE",
  "environment": "现场环境",
  "strategy": "WITH_MISSING_UPSTREAMS",
  "entries": [{"modelSpecId": "预览中的财务模型UUID", "sortOrder": 0, "selectedReason": "06patch升级财务域全量重算"}],
  "reason": "06patch升级财务域：保留ODS原始数据，重算加工结果"
}
```

## 验收与回滚

- ODS：四张旧表原字段数据、ID、行数和视图定义保持；新增字段可空。新增合同表接入范围有记录。
- 旧四张大屏：逐屏查询成功，核对金额单位、年度、筛选及明细；记录重算前后指标差异。差异按新源码口径解释，不要求重算后的指标机械等于旧版本。
- 新屏：按年度×合同取有效记录，验证跨年不重复累计、筛选级联、重复接入后的有效版本与金额。
- 平台：归属与就绪、当前模型版本、真实构建/质量结果、物理关系证据一致；重新检查不再报告本次列出的缺记录和结构差异。
- 失败后保持调度暂停，先判断可通过正式失败候选恢复/重试的范围；不得先清库或删除 ODS。
- 如需整体回退：停止写入，将两个备份先恢复到隔离实例核对，再按已确认的恢复窗口从同一备份集恢复 `biadmin`、`dts_platform`，并通过 Compose 回退到已记录的旧 platform 镜像 ID。恢复顺序及命令必须在预演中记录，切勿向仍在运行的业务库盲目 `pg_restore --clean`。
- 本次为扩展迁移，回退应用时可保留四个新增空字段，不做删除列操作。模型元数据和重算结果的回退依靠上述协调备份，不能只回退镜像。
- 发布审批前必须补入：备份恢复演练结果、SQL 演练结果、正式源码 SHA/镜像 ID/包校验和。未演练记为 GAP，未现场运行不能标为完成。

## 后续 PJM

独立列出原始表、视图依赖、旧模型和正式 PJM 包，先做字段差异与数据量核对；仅为确认的差异编写扩展迁移。用修复后的平台重新导入 PJM、EQP 包时，`etl_time` 等带时区字段同样会显示为字段类型变化，属于预期，按导入更新处理。复用“原始数据保留 → 归属/数据确认 → 全域正式加工 → 真实构建证据 → 页面验收”的流程。PJM/EQP 共享来源和跨方案依赖必须在预览中明确；不得直接套用财务表清单或扩大重算到未确认域。

## 2026-11-09 已执行的验证

- Maven 正式模块测试入口：`-f source/pom.xml -pl dts-platform -am`，执行 `ModelPackageTemporalTypesTest,ModelPackageCanonicalProjectorTest,ModelStructureBuildServiceTest,ModelReleaseCandidateBuildServiceTest,OdsSchemaDiffTest,OdsPreparationServiceTest`，64 项通过。新回归用例先复现两个带时区失败，再修复通过。
- 演练目录：`builds/offline/finance-upgrade-rehearsal-20261109155312`，两份只读现场快照恢复到临时 PostgreSQL；快照不是停写后的正式回滚备份。
- 正式财务包 SHA256：`fc64a4eb38d251bb62abee8c0330bf012bc2d98b549f32a4e7065c4e94e6f86a`。
- 演练镜像：`postgres:17.6` / `sha256:fd0bfa08287c27c8dc5187c93e041d60e6dac623a65117d3ac7f7e7988e01608`；`dts-dbt:1.10.0` / `sha256:c1359c3317b6cead9f64e58694c763ad112441219ebfe6a9fb8d14656addf80e`，均为 linux/arm64。
- SQL 扩展连续执行两次成功，原 STG 视图保持可查询；四张旧 ODS 的行数和原字段 MD5 在扩展后、完整 dbt 构建后均逐字一致。
- 用上述现场 ODS 快照及新增科研合同测试 CSV 执行正式包：29 个模型构建成功，87 项数据测试通过，WARN=0、ERROR=0。此项没有通过平台接口创建候选，不代表现场平台元数据已接管。
- 五张财务屏的 43 条 SQL，共 220 次筛选组合执行，0 失败；此项为数据库 SQL 验证，不代表浏览器交互验收。
- 错误库名被拒绝；预置不兼容的周期字段类型时，整笔扩展回滚，未留下同一事务其他新增列。两个失败路径均在隔离库验证。
- 临时测试容器已停止并自动移除；正式容器、数据库和部署目录未修改。
- 评审修正（同日）：新增 `ModelStructureBuildServiceTest.aTimezoneColumnMatchesTheBuiltTableOnceTheImportKeepsTheZone`，验证按修复后导入器登记的 `etl_time` 与 dbt 建出的带时区表一致（保留），旧导入登记的 `timestamp` 仍报字段变化；上列 6 个测试类加新测试共 70 项通过。
- 扩展 SQL 改为 psql 变量后，在临时 `postgres:17.6` 中用非默认库名和 schema 演练：未传变量、库名不符、schema 不符均中止且不加列；正确参数连续执行两次成功，依赖视图可查询；预置不兼容字段时整笔回滚。
- 仍未执行：停写后的正式备份、平台镜像部署、原模型更新与 ODS 接管、现场全量加工/发布、浏览器验收。完整现场回滚演练仍为 GAP。
