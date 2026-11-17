# F3 发布安全计划

日期：2026-11-17。范围：本轮C1～C4及受控运行源码；不包含F2发布。风险：高，涉及不可变运行计划、取消恢复、物理身份及跨服务运行协议。G3状态：GAP，6项ARM64镜像与运行文件包已正式构建/核验；尚未部署、业务验收或回退演练，不宣称可上线。

## 迁移策略

| 阶段 | 内容 | 本次范围 | 证据/限制 |
| --- | --- | --- | --- |
| Expand | 运行计划表、取消/恢复/策略/占用字段、物理来源及对象ID、查询与唯一索引 | 是 | 12个changeSet在独立真实PostgreSQL最小历史夹具执行、重入及前置条件验证；非现场完整升级 |
| Migrate | 历史物理身份回填、默认确认、业务数据改写 | 否 | 历史身份保持UNKNOWN，不猜测来源/OID或补造完整覆盖声明 |
| Contract | 删除原字段、旧审计或历史运行 | 否 | 不借本轮迁移删除业务记录 |

原两份 changelog 的已发布 SQL 与原校验和保留，只额外接纳已知 3dd535b48 的六个精确校验和。新增独立 `20261117_02_model_index_recovery.xml`：只清理当前 schema、对应目标表拥有的同名无效索引，删除锁等待最多 2 秒，再通过非事务 CONCURRENTLY / IF NOT EXISTS 恢复；有效索引保留。原变更遇到已存在的目标索引时跳过重复 CREATE，后续独立恢复步骤仍须成功。占用唯一索引要求活跃运行先收尾，升级前须在目标库核验以下排空查询返回0行，否则`20261117_23_model_output_claim`前置条件将按设计`HALT`阻止启动：

```sql
SELECT id, tenant_id, model_spec_id, status, operational_active_claim_key
  FROM modeling_pipeline_run
 WHERE run_purpose = 'OPERATIONAL_RUN'
   AND operational_active_claim_key IS NOT NULL;
```

失败后须核对活跃运行收尾状态、`pg_index`有效性与Liquibase记录。上述“同表索引已存在”的自动前置分支使用 MARK_RAN，恢复失败仍阻断升级；禁止人工 MARK_RAN 或 clearCheckSums 跳过失败。新增列和表不等于可随时drop；已有新记录后仅保留扩展schema并前向修复，禁止执行破坏性rollback丢弃运行证据。

## 消费者与部署顺序

| 消费者 | 变更与依据 | 处置 |
| --- | --- | --- |
| dts-platform仓库/服务/REST | ModelRunPlanContract、PlanOperationalRunService、物理观测和结构确认账本 | 先停新触发、收尾活跃运行，备份，验证迁移，再切换同SHA后端 |
| Airflow工厂 | services/dts-airflow/extra/dts_runtime/dbt_task_factory.py | 与平台和运行脚本同时交付，不能混用停止/回执协议 |
| dbt运行器及平台宏 | run-model-build.sh、run-with-plan.py、macros/dts_data_run.sql | 正式包必须包含脚本、唯一平台宏和固定依赖；不现场联网补装/写补丁 |
| 原建模/运维/目录图前端 | modelSpecApi、模型工作台、运维运行计划、共享LineageGraph | 同SHA资源；原菜单/角色保留。新关系草稿仅设计空模式，旧客户端不得覆盖 |
| F2接入消费者 | ModelIngestionTargetService（本轮只读） | 使用已部署物理版本与明确事实，不让F3发布/质量/资产状态控制接入生命周期 |

GitNexus预编辑已报告ModelLifecycleContract、ModelLifecycleService、ModelRunPlanContract、modelSpecApi和共享LineageGraph等HIGH/CRITICAL影响；最终detect-changes另附统一验证记录。调用图有跨语言/动态调用和索引上限，零调用不作为无影响结论。

## 发布和回退步骤

1. 本机完成测试/图分析，明确提交并推送；84.99干净v2.2.4工作区fetch与ff-only同步，逐字核对目标SHA。
2. 读取该提交imgversion.conf，通过仓库builds/dts-build.sh正式入口构建所需dts-platform、dts-platform-webapp、dts-dbt和Airflow产物。记录旧选定镜像ID、新镜像ID/架构、源码SHA、构建manifest及交付包校验和；不得自定tag。
3. 正式包完成后才准备具体部署变更，取得用户确认。部署目录仅接收正式包/Compose配置，不从开发目录起第二套环境，不对运行容器cp或挂载源码。
4. 部署前停止新触发并按协议确认进程/数据库停止；保存数据库与选定服务配置/旧镜像引用。迁移前备份和恢复须在隔离环境演练；当前为NOT_RUN。
5. 优先在同schema上前向修复。应用退回须选择能识别新计划/事件/草稿的兼容版本，并暂停未兼容的编辑和触发入口；旧运行计划过期后重新生成，新策略声明重新人工确认。
6. 已提交范围替换/增量数据不随应用回退撤销；需依据独立业务备份和回执制定恢复。影子目标切换与业务数据恢复另行确认，不自动回滚数据。

回退命令、备份恢复和演练结果：GAP，须基于最终包、实际Compose服务名、已保留镜像ID和数据库备份填写后执行；当前不提供未经核对的部署/删表命令。

## 发布前未关闭项

- dts-platform全量仍有140项原HEAD同名失败，未将基线比较计为PASS。
- 6项ARM64镜像及运行文件包已核验；完整离线镜像包、容器功能、认证后的完整页面、真实规模预算与回退演练仍未通过，组件mock和最小迁移夹具不代替这些证据。
- 清洗和更正SQL已有真实数据库验证，但跨服务dbt/Airflow整链仍待同包验证。

结果见[统一验证记录](../../../it/f3-modeling/implementation-closeout-20261117/README.md)。在这些GAP关闭前保持相关Task未完成，不标记F3或G3/G4通过。

正式产物、资源预检限制、测试栈整体重启范围和部署确认要求见[部署前记录](../../../it/f3-modeling/arm64-closeout-20261117/README.md)。
