# CEPRI Sprint 1 运行与故障处理

[计划](README.md) · [手动验收](it/README.md) · [开发验证](it/developer-checks.md) · [交付核对](release-plan.md)

## 首次开放

1. 管理员分别核对业务端 `dts.dev.yuzhicloud.com` 和管理端 `dtsadmin.dev.yuzhicloud.com` 的登录回调、业务角色、密级上限、审批与存储设置。使用独立 CEPRI 接入库和 PostgreSQL 目标，禁止共享其他环境的存储。
2. 由表所有者在项目专用 schema 预建目标，核对 [RES-01 DDL](../../../source/dts-ingestion/src/main/resources/wind/ddl/ods_wind_res_series.RES-01.sql) 的专用标记、列类型及唯一约束。生产和验收使用不同项目与不同表。将 DDL 中的目标名改为实际预审表名后再由管理员执行。禁止给既有共享表补专用标记。
3. 在接入元数据库使用[项目绑定脚本](../../../source/dts-ingestion/src/main/resources/wind/ddl/res-project-grant.sql)，由管理员提供 project_id、project_name、datasource_id、target_table 和 member_login。一个项目只能绑定一张表，同一数据源与表只能归一个项目。表名使用小写 schema.table。新增成员需复用该项目的原始绑定。项目授权不授予目标库直连权限。
4. 在平台同步目标表的资产目录。核实数据源 UUID、schema、表名对应唯一启用资产，账号具备数据源、来源任务、文件密级和资产读取权限。导出另需 EXPORT 权限。若有当前专用查询不能执行的行过滤或列脱敏，保持拒绝，请管理员复核适用策略。禁止为排障关闭既有保护。
5. 标准包检查使用 `bash tests/test_res_contract.sh`。201 项标准中 189 项有物理列，123 项待专业释义，12 项仅预留。版本 RES-01-v1 已绑定摘要，同名版本禁止原地覆盖。单位或映射需变更时发布独立版本并保留旧版读取能力。
6. 不扫描或自动上传样例。按验收册由用户预览并取消，再确认 F01，核对后处理 F02、F03。最后在另一独立空目标手选 25 份。用户取消预览后不新建接入任务，暂存文件按原保留策略清理。

## 从任务到数据

- 在离线文件接入的 RES 区域展开「查看已入库算例、比较曲线与导出」，选择目标库和项目。也可进入接入任务详情，展开「质量报告、复核与原始行追溯」或「项目有效算例分析与导出」。资产目录和模型工作台通过已核实的目标绑定打开相同报告及分析。
- 查询和导出以有效修订清单为准。任务详情保留历史版本及原件回查。Q06 的全零与非零常量提示可复核，复核记录不改值。点数统计按原始窗口计算。图上标注显示点数、全量点数和缺口，明细逐页查看，CSV 包含完整已选区间。
- 排障时记录项目、任务号、执行号、批次号、修订编号、时间窗、错误码和审计流水。禁止在工单内附密钥、原始行、下载文件、令牌或内部路径。

| 现象 | 处理与停止条件 |
|---|---|
| 看不到项目、报告或算例 | 先核对登录账号和项目成员，再核对数据源、资产与密级。403 需重新核对授权。503 需恢复依赖后重查。未取得有效响应不能认定项目为空。 |
| 列、单位、空值、时间错误 | 按文件名、物理行及原始列定位。数据中间空行会阻断。末尾空行不计入数据行。缺口、完整性不符时核实来源范围，禁止补零。 |
| 重复或版本冲突 | 同一目标内同摘要复用已有结果。内容改变且属于同一算例时选择「作为新修订」。当前版本已变化时刷新后由用户重新确认。 |
| 执行响应超时 | 先查原批次和原执行记录。RUNNING、VERIFYING 或提交结果不明时先对账，不直接重提。仅确认零写入的失败任务允许补交。 |
| 批次部分失败 | 保留成功项，核对失败原因与原件摘要，用户只选可恢复项。禁止清表、覆盖成功算例或以整批重放代替对账。 |
| 来源回查 404、409 | 分别核对物理行是否属于数据段、原件摘要与目标值是否一致。摘要或值冲突时停止使用受影响结果并保全证据。 |
| 导出撤权或审计失败 | 核对 EXPLORE_RESULTSET_EXPORT 的 BEGIN 和终态以及资产导出授权。拒绝时不交付文件。复核和来源访问查 INGESTION_FILE_RECHECK。 |

## 只读核对

管理员使用批准的只读账号分别核对两库。普通用户只用平台页面。下例为 psql 变量，目标表名替换成已审核的专表名。

接入库查当前可发布版本。

```sql
SELECT case_key, revision_id, revision_no, task_id, execution_id, row_count,
       start_time_s, end_time_s, quality_status
FROM wind_res_effective_revision
WHERE target_datasource_id = :'datasource_id'::uuid AND target_table = :'target_table'
ORDER BY case_key;
```

项目目标库按指定修订、任务及执行核对行数与时间。换版后同一张表可能含多个历史修订。

```sql
SELECT count(*), count(DISTINCT time_s), min(time_s), max(time_s),
       min(source_line), max(source_line)
FROM public.ods_wind_res_series
WHERE revision_id = :'revision_id'::uuid AND _dts_task_id = :'task_id'::bigint
  AND _dts_execution_id = :'execution_id'::bigint;
```

首批单文件应为 6,001 个时刻，50～650 秒，物理行 4～6,004。C12 独立空表首轮应有 25 个有效修订、150,025 行。存在历史版本时只按有效清单核对。

## 工作台值守

管理员在计算节点管理核查节点准入、Docker 双向 TLS、共享目录、Hub 持久卷、回连地址和证书。回连仅允许可信管理网。监控与探活失败时禁止按猜测的可用卡数分配。先核对实机 PCI 地址、设备映射和驱动，再开放相应规格。

切换节点前先保存文件。停止或切换受阻时，核对 Hub 服务、实际容器、会话和卡位占用，确认旧实例已停止再回收。节点下线先停止新调度，核实在用会话。不得直接删除占用记录、工作目录或持久卷。C13～C15 在受控环境核对双视图、用户隔离和跨节点文件连续性。
