# 模型与任务的外键关系图（84.99 dts_platform，2026-11-17 只读查询）

从 `modeling_model_spec` 和 `modeling_plan_execution_binding` 出发，向下递归 8 层。删除方式：a = NO ACTION，r = RESTRICT，c = CASCADE。真删除模型时，必须按从子表到父表的顺序删除。

| 父表 | 子表 | 外键列 | 删除方式 |
|---|---|---|---|
| `modeling_dbt_implementation_draft` | `modeling_dbt_implementation_draft_file` | `draft_id` | c |
| `modeling_dbt_runtime_profile_lease` | `modeling_materialization_dispatch` | `profile_lease_id` | r |
| `modeling_dbt_runtime_profile_lease` | `modeling_operational_run_dispatch` | `profile_lease_id` | r |
| `modeling_materialization_dispatch` | `modeling_materialization_source_pin` | `dispatch_id` | r |
| `modeling_model_definition_event` | `modeling_model_definition_event` | `head_after_id,model_spec_id,tenant_id` | a |
| `modeling_model_definition_event` | `modeling_model_definition_event` | `model_spec_id,publication_id,tenant_id` | a |
| `modeling_model_definition_event` | `modeling_model_definition_input` | `owner_model_id,publication_id,tenant_id` | a |
| `modeling_model_definition_event` | `modeling_plan_execution_binding_entry` | `definition_publication_id,model_spec_id,tenant_id` | r |
| `modeling_model_implementation` | `modeling_model_implementation_revision` | `implementation_id,tenant_id` | a |
| `modeling_model_implementation` | `modeling_model_release_candidate_entry` | `implementation_id,tenant_id` | r |
| `modeling_model_implementation` | `modeling_plan_execution_binding_entry` | `implementation_id` | r |
| `modeling_model_implementation_revision` | `modeling_model_implementation` | `id,implementation_revision,tenant_id` | a |
| `modeling_model_implementation_revision` | `modeling_model_release_candidate_entry` | `implementation_checksum,implementation_id,implementation_mode,implementation_revision,tenant_id` | r |
| `modeling_model_lifecycle_event` | `modeling_plan_execution_binding_entry` | `published_release_id` | r |
| `modeling_model_release_candidate_entry` | `modeling_pipeline_run` | `release_candidate_entry_id,tenant_id` | r |
| `modeling_model_spec` | `modeling_catalog_model_serving_projection` | `model_spec_id,tenant_id` | r |
| `modeling_model_spec` | `modeling_dbt_artifact` | `model_spec_id` | a |
| `modeling_model_spec` | `modeling_dbt_implementation_draft` | `model_spec_id` | a |
| `modeling_model_spec` | `modeling_lineage_edge` | `from_model_spec_id` | a |
| `modeling_model_spec` | `modeling_lineage_edge` | `to_model_spec_id` | a |
| `modeling_model_spec` | `modeling_model_access` | `model_spec_id,tenant_id` | a |
| `modeling_model_spec` | `modeling_model_context_migration_evidence` | `model_spec_id,tenant_id` | r |
| `modeling_model_spec` | `modeling_model_context_migration_issue` | `model_spec_id,tenant_id` | r |
| `modeling_model_spec` | `modeling_model_implementation` | `model_spec_id` | a |
| `modeling_model_spec` | `modeling_model_implementation_command_receipt` | `model_spec_id,tenant_id` | r |
| `modeling_model_spec` | `modeling_model_lifecycle_event` | `model_spec_id` | a |
| `modeling_model_spec` | `modeling_model_reclassification_command` | `model_spec_id` | a |
| `modeling_model_spec` | `modeling_model_release_candidate_entry` | `model_spec_id,plan_id,tenant_id` | r |
| `modeling_model_spec` | `modeling_model_spec_revision` | `model_spec_id` | a |
| `modeling_model_spec` | `modeling_model_spec_revision` | `model_spec_id,tenant_id` | a |
| `modeling_model_spec` | `modeling_ods_generation_fence` | `model_spec_id` | a |
| `modeling_model_spec` | `modeling_ods_preparation` | `model_spec_id` | a |
| `modeling_model_spec` | `modeling_ods_rebuild` | `model_spec_id` | a |
| `modeling_model_spec` | `modeling_ods_target` | `model_spec_id` | a |
| `modeling_model_spec` | `modeling_physical_relation_observation` | `model_spec_id` | r |
| `modeling_model_spec` | `modeling_pipeline_run` | `model_spec_id` | a |
| `modeling_model_spec` | `modeling_plan_execution_binding_entry` | `model_spec_id` | r |
| `modeling_model_spec_revision` | `modeling_model_definition_event` | `model_checksum,model_revision,model_spec_id,tenant_id` | a |
| `modeling_model_spec_revision` | `modeling_model_definition_input` | `tenant_id,upstream_checksum,upstream_model_id,upstream_revision` | a |
| `modeling_model_spec_revision` | `modeling_model_definition_restore` | `model_spec_id,source_checksum,source_revision,tenant_id` | a |
| `modeling_model_spec_revision` | `modeling_model_definition_restore` | `model_spec_id,target_checksum,target_revision,tenant_id` | a |
| `modeling_model_spec_revision` | `modeling_model_reclassification_command` | `model_spec_id,result_revision` | a |
| `modeling_model_spec_revision` | `modeling_model_release_candidate_entry` | `checksum,model_spec_id,revision,tenant_id` | r |
| `modeling_ods_rebuild` | `modeling_ods_generation_fence` | `job_id` | a |
| `modeling_ods_target` | `modeling_ods_ingestion_evidence` | `target_id` | a |
| `modeling_ods_target` | `modeling_ods_rebuild` | `target_id` | a |
| `modeling_pipeline_run` | `modeling_dbt_runtime_profile_lease` | `pipeline_run_id` | r |
| `modeling_pipeline_run` | `modeling_physical_relation_observation` | `pipeline_run_id` | r |
| `modeling_plan_execution_binding` | `modeling_operational_run_dispatch` | `binding_id` | r |
| `modeling_plan_execution_binding` | `modeling_physical_relation_observation` | `execution_binding_id` | r |
| `modeling_plan_execution_binding` | `modeling_pipeline_run` | `execution_binding_id` | r |
| `modeling_plan_execution_binding` | `modeling_plan_execution_binding_entry` | `binding_id` | r |
| `modeling_plan_execution_binding` | `modeling_run_plan` | `binding_id` | r |

另有引用 `model_spec_id` 但没有外键的表（删除时同样要清）：`modeling_build_wait`、`modeling_execution_binding_entry_snapshot`（视图/表待确认）、`modeling_model_definition_event`、`modeling_model_definition_restore`、`modeling_model_spec_import_apply_result`。上线前在目标库重新跑同样的查询核对。

查询语句：

```sql
with recursive fk as (
  select c.conrelid::regclass::text child, c.confrelid::regclass::text parent, c.confdeltype d,
         (select string_agg(a.attname, ',') from pg_attribute a where a.attrelid=c.conrelid and a.attnum=any(c.conkey)) cols
    from pg_constraint c where c.contype='f'),
walk(t, depth) as (
  select 'modeling_model_spec'::text, 0 union select 'modeling_plan_execution_binding', 0
  union select fk.child, w.depth+1 from fk join walk w on fk.parent=w.t where w.depth<8)
select distinct fk.parent, fk.child, fk.cols, fk.d from fk where fk.parent in (select t from walk) order by 1,2;
```
