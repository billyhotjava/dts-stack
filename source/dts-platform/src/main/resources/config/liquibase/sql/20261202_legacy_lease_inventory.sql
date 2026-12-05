WITH pointers AS (
    SELECT d.profile_lease_id lease_id, d.id dispatch_id, d.tenant_id, d.execution_target_key,
           d.airflow_run_id, c.environment, 'RELEASE_BUILD' kind
      FROM modeling_materialization_dispatch d
      JOIN modeling_model_release_candidate c ON c.id=d.candidate_id AND c.tenant_id=d.tenant_id
     WHERE d.profile_lease_id IS NOT NULL
    UNION ALL
    SELECT d.profile_lease_id, d.id, d.tenant_id, d.execution_target_key,
           d.airflow_run_id, b.environment, 'OPERATIONAL_RUN'
      FROM modeling_operational_run_dispatch d
      JOIN modeling_plan_execution_binding b ON b.id=d.binding_id AND b.tenant_id=d.tenant_id
     WHERE d.profile_lease_id IS NOT NULL
)
SELECT l.id, l.status, count(p.dispatch_id) AS pointer_count,
       count(p.dispatch_id) FILTER (WHERE p.tenant_id=l.tenant_id AND p.execution_target_key=l.execution_target_key
           AND p.airflow_run_id=l.dag_run_id AND upper(p.environment)=upper(l.environment)
           AND r.tenant_id=l.tenant_id AND r.pipeline_run_group_id=p.dispatch_id AND r.run_purpose=p.kind) AS matched_count
  FROM modeling_dbt_runtime_profile_lease l
  LEFT JOIN pointers p ON p.lease_id=l.id
  LEFT JOIN modeling_pipeline_run r ON r.id=l.pipeline_run_id
 WHERE l.pipeline_run_id IS NOT NULL
 GROUP BY l.id,l.status
