package com.yuzhi.dts.ingestion.repository;

import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for the IngestionExecution entity.
 */
@Repository
public interface IngestionExecutionRepository extends JpaRepository<IngestionExecution, Long> {

    interface ResourceOccupant {
        Long getId();
        Long getTaskId();
        default String getTaskName() {
            return null;
        }
        default String getOwnerDept() {
            return null;
        }
        Instant getCreatedAt();
        String getStatus();
        String getSnapshot();
        String getTaskSnapshot();
    }

    @Query(value = """
        select e.id as id, e.task_id as taskId, t.name as taskName, t.owner_dept as ownerDept,
               e.created_at as createdAt, e.status as status,
               cast(e.admission_snapshot as text) as snapshot,
               case when e.admission_snapshot is null then cast(r.task_snapshot as text) else null end as taskSnapshot
        from ingestion_execution e
        left join ingestion_task t on t.id=e.task_id
        left join ingestion_task_revision r on r.id=e.task_revision_id and r.task_id=e.task_id
        where lower(e.status) in ('preparing','pending','queued','running','cancel_requested')
        order by e.created_at,e.id
        """, nativeQuery = true)
    List<ResourceOccupant> findResourceOccupants(Pageable pageable);

    @Query(value = """
        select e.* from ingestion_execution e
        where lower(e.status)='preparing' and e.preparation_claim_id is null
          and e.id>:afterId and e.id<=:throughId
          and e.admission_snapshot is not null
          and (e.admission_snapshot->>'dispatchedAt' is null
               or cast(e.admission_snapshot->>'dispatchedAt' as timestamptz) < cast(:before as timestamptz))
        order by e.id
        """, nativeQuery = true)
    List<IngestionExecution> findAwaitingAdmission(@Param("before") String before,
        @Param("afterId") long afterId, @Param("throughId") long throughId, Pageable pageable);

    @Query(value = """
        select p.path from (select unnest(cast(:paths as text[])) as path) p
        where exists(select 1 from ingestion_task t where t.addax_job_path=p.path)
           or exists(select 1 from ingestion_task_revision r where r.task_snapshot->>'addaxJobPath'=p.path
                      or r.published_dag_path=p.path or r.staged_dag_path=p.path)
           or exists(select 1 from ingestion_execution e,
                     lateral jsonb_array_elements(e.runtime_artifacts->'files') f
                     where e.id<>:owner and f->>'path'=p.path)
        """, nativeQuery = true)
    List<String> findSharedRuntimeArtifactPaths(@Param("paths") String[] paths, @Param("owner") long owner);

    interface ArtifactCandidate { Long getId(); Long getTaskId(); }

    @Query(value = """
        select id,task_id as taskId from ingestion_execution
        where id>:afterId and runtime_artifacts is not null and artifacts_cleaned_at is null
          and lower(status) in ('success','failed','cancelled') and end_time<:before
          and (failure_category is null or failure_category<>'COMMIT_UNCONFIRMED')
        order by id
        """, nativeQuery = true)
    List<ArtifactCandidate> findArtifactCandidates(@Param("afterId") long afterId,
        @Param("before") Instant before, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from IngestionExecution e join fetch e.task where e.id = :executionId")
    Optional<IngestionExecution> findByIdForUpdate(@Param("executionId") Long executionId);

    /**
     * 根据任务ID查询执行历史
     */
    Page<IngestionExecution> findByTaskId(Long taskId, Pageable pageable);

    /**
     * 根据任务ID + 受控版本查询执行历史
     */
    Page<IngestionExecution> findByTaskIdAndRevisionNumber(Long taskId, Integer revisionNumber, Pageable pageable);

    @Query("""
        select e from IngestionExecution e
        where e.task.id = :taskId
          and e.revisionNumber = :revisionNumber
          and (:status is null or lower(e.status) = lower(:status))
          and (:filterFailureCategories = false or upper(e.failureCategory) in :failureCategories)
        """)
    Page<IngestionExecution> findByTaskIdAndRevisionNumberWithFilters(
        @Param("taskId") Long taskId,
        @Param("revisionNumber") Integer revisionNumber,
        @Param("status") String status,
        @Param("failureCategories") Collection<String> failureCategories,
        @Param("filterFailureCategories") boolean filterFailureCategories,
        Pageable pageable
    );

    /**
     * 根据任务ID + 状态查询执行历史
     */
    Page<IngestionExecution> findByTaskIdAndStatusIgnoreCase(Long taskId, String status, Pageable pageable);

    /**
     * 根据任务ID + 失败分类查询执行历史
     */
    Page<IngestionExecution> findByTaskIdAndFailureCategoryIgnoreCase(Long taskId, String failureCategory, Pageable pageable);

    /**
     * 根据任务ID + 状态 + 失败分类查询执行历史
     */
    Page<IngestionExecution> findByTaskIdAndStatusIgnoreCaseAndFailureCategoryIgnoreCase(
        Long taskId,
        String status,
        String failureCategory,
        Pageable pageable
    );

    @Query(
        "select e from IngestionExecution e where e.task.id = :taskId and lower(e.status) = lower(:status) and lower(e.failureCategory) in :failureCategories"
    )
    Page<IngestionExecution> findByTaskIdAndStatusIgnoreCaseAndFailureCategoriesIgnoreCase(
        @Param("taskId") Long taskId,
        @Param("status") String status,
        @Param("failureCategories") Collection<String> failureCategories,
        Pageable pageable
    );

    @Query("select e from IngestionExecution e where e.task.id = :taskId and lower(e.failureCategory) in :failureCategories")
    Page<IngestionExecution> findByTaskIdAndFailureCategoriesIgnoreCase(
        @Param("taskId") Long taskId,
        @Param("failureCategories") Collection<String> failureCategories,
        Pageable pageable
    );

    /**
     * 根据执行ID查找
     */
    Optional<IngestionExecution> findByExecutionId(String executionId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from IngestionExecution e where e.id = :executionId")
    Optional<IngestionExecution> findByIdForQualityWorkflowUpdate(@Param("executionId") Long executionId);

    Optional<IngestionExecution> findByBatchId(String batchId);

    @Query("select e from IngestionExecution e join fetch e.task where e.batchId = :batchId")
    Optional<IngestionExecution> findByBatchIdWithTask(@Param("batchId") String batchId);

    Optional<IngestionExecution> findFirstByParentExecutionId(Long parentExecutionId);

    /**
     * 根据任务和执行ID查找
     */
    Optional<IngestionExecution> findFirstByTaskIdAndExecutionId(Long taskId, String executionId);

    @Query("select e from IngestionExecution e join fetch e.task where e.task.id=:taskId and "
        + "((e.airflowDagId=:dagId and e.executionId=:runId) or (e.submissionDagId=:dagId and e.submissionRunId=:runId))")
    Optional<IngestionExecution> findFirstByTaskIdAndAirflowDagIdAndExecutionId(
        @Param("taskId") Long taskId, @Param("dagId") String airflowDagId, @Param("runId") String executionId);

    /**
     * 根据状态查询执行历史
     */
    Page<IngestionExecution> findByStatus(String status, Pageable pageable);

    /**
     * 根据状态查询执行历史（带 fetch join task 避免 N+1）
     */
    @Query("select e from IngestionExecution e join fetch e.task t where lower(e.status) = lower(:status)")
    List<IngestionExecution> findByStatusWithTask(@Param("status") String status);

    @Query("select coalesce(max(e.id), 0) from IngestionExecution e where lower(e.status) = 'running'")
    long findMaxRunningExecutionId();

    @Query("select coalesce(max(e.id), 0) from IngestionExecution e where lower(e.status) = 'cancel_requested'")
    long findMaxCancelRequestedExecutionId();

    @Query("""
        select e from IngestionExecution e join fetch e.task
        where lower(e.status) = 'cancel_requested' and e.id > :afterId and e.id <= :throughId
        order by e.id
        """)
    List<IngestionExecution> findCancellationPollBatch(
        @Param("afterId") long afterId, @Param("throughId") long throughId, Pageable pageable
    );


    @Query("""
        select e from IngestionExecution e join fetch e.task
        where lower(e.status) = 'running' and e.id > :afterId and e.id <= :throughId
        order by e.id
        """)
    List<IngestionExecution> findRunningPollBatch(
        @Param("afterId") long afterId, @Param("throughId") long throughId, Pageable pageable
    );

    /**
     * 查询任务的最新一次执行记录
     */
    @Query(value = "select * from ingestion_execution where task_id=:taskId order by created_at desc,id desc limit 1", nativeQuery = true)
    Optional<IngestionExecution> findFirstByTaskIdOrderByCreatedAtDesc(@Param("taskId") Long taskId);

    @Query(value = """
        select (select latest.id from ingestion_execution latest where latest.task_id=:taskId
            order by latest.created_at desc,latest.id desc limit 1) <> :executionId
        """, nativeQuery = true)
    boolean existsLaterAttempt(@Param("taskId") Long taskId, @Param("executionId") Long executionId);

    /**
     * 删除任务的全部执行记录
     */
    void deleteByTaskId(Long taskId);

    List<IngestionExecution> findByCreatedAtBetweenOrderByCreatedAtAsc(Instant from, Instant to);

    List<IngestionExecution> findByTaskIdAndCreatedAtBetweenOrderByCreatedAtAsc(Long taskId, Instant from, Instant to);

    @Query("select count(e) from IngestionExecution e where e.task.id = :taskId and lower(e.status) in :statuses")
    long countByTaskIdAndStatusesIgnoreCase(@Param("taskId") Long taskId, @Param("statuses") Collection<String> statuses);

    @Query(
        "select count(e) from IngestionExecution e where e.task.sourceDataSourceId = :sourceDataSourceId and lower(e.status) in :statuses"
    )
    long countBySourceDataSourceIdAndStatusesIgnoreCase(
        @Param("sourceDataSourceId") java.util.UUID sourceDataSourceId,
        @Param("statuses") Collection<String> statuses
    );

    @Query("select e from IngestionExecution e join fetch e.task t where lower(e.status) in :statuses")
    List<IngestionExecution> findByStatusesIgnoreCase(@Param("statuses") Collection<String> statuses);

    /**
     * Find failed executions due for automatic retry.
     */
    @Query("""
        select e from IngestionExecution e join fetch e.task t
        where e.status = 'failed' and lower(t.status) = 'active'
          and e.retryExhausted = false
          and e.nextRetryAt is not null
          and e.nextRetryAt <= :now
        order by e.nextRetryAt asc, e.id asc
        """)
    List<IngestionExecution> findDueForRetry(@Param("now") Instant now, Pageable pageable);

    @Query("""
        select e from IngestionExecution e join fetch e.task t
        where lower(e.status) = 'success'
          and e.qualityWorkflowStatus in ('PENDING', 'TRIGGERING', 'RETRY_WAIT')
          and e.qualityWorkflowNextRetryAt is not null
          and e.qualityWorkflowNextRetryAt <= :now
        order by e.qualityWorkflowNextRetryAt asc
        """)
    List<IngestionExecution> findDueQualityWorkflowRetries(@Param("now") Instant now, Pageable pageable);
    @Query("select case when e.submissionDagId=:dagId then e.submissionRunId else e.executionId end from IngestionExecution e "
        + "where e.task.id=:taskId and ((e.airflowDagId=:dagId and e.executionId in :runIds) "
        + "or (e.submissionDagId=:dagId and e.submissionRunId in :runIds))")
    List<String> findHistoryRunIds(@Param("taskId") Long taskId, @Param("dagId") String dagId,
        @Param("runIds") java.util.Collection<String> runIds);

    @Query("select coalesce(max(e.id),0) from IngestionExecution e where lower(e.status)='preparing'")
    long findMaxPreparingExecutionId();

    @Query("select e from IngestionExecution e join fetch e.task where lower(e.status)='preparing' "
        + "and e.createdAt <= :cutoff and e.id > :afterId and e.id <= :throughId order by e.id asc")
    List<IngestionExecution> findStalePreparing(@Param("cutoff") Instant cutoff, @Param("afterId") long afterId,
                                              @Param("throughId") long throughId, Pageable pageable);

    @Query(value = """
        select e.* from ingestion_execution e
        left join ingestion_task_revision r on r.id=e.task_revision_id and r.task_id=e.task_id
        where e.task_id=:taskId and (cast(:environment as text) is null
            or r.task_snapshot#>>'{destinationConfig,modelTarget,environment}'=:environment)
        order by e.created_at desc,e.id desc
        """, nativeQuery = true)
    List<IngestionExecution> findLatestFactAttempt(@Param("taskId") long taskId,
        @Param("environment") String environment, Pageable pageable);

    @Query(value = """
        select e.* from ingestion_execution e
        left join ingestion_task_revision r on r.id=e.task_revision_id and r.task_id=e.task_id
        where e.task_id=:taskId and lower(e.status)='success'
          and (cast(:environment as text) is null
            or r.task_snapshot#>>'{destinationConfig,modelTarget,environment}'=:environment)
        order by e.created_at desc,e.id desc
        """, nativeQuery = true)
    List<IngestionExecution> findLatestCommittedFact(@Param("taskId") long taskId,
        @Param("environment") String environment, Pageable pageable);

    /** Candidate discovery uses immutable revision metadata; the facts service validates the committed receipt. */
    @Query(value = """
        with requested as (
            select distinct schema_name, table_name
              from unnest(cast(:schemas as text[]), cast(:tables as text[])) target(schema_name, table_name)
        ), matching as (
            select e.id, e.end_time, requested.schema_name, requested.table_name,
                   row_number() over (partition by requested.schema_name, requested.table_name
                                      order by e.end_time desc, e.id desc) as batch_rank
              from ingestion_execution e
              join ingestion_task task on task.id = e.task_id
              join ingestion_task_revision revision on revision.id = e.task_revision_id and revision.task_id = e.task_id
              cross join lateral (
                  select revision.task_snapshot->'destinationConfig' as destination,
                         revision.task_snapshot#>'{destinationConfig,modelTarget}' as model,
                         revision.task_snapshot->'sourceConfig' as source
              ) cfg
              cross join lateral (
                  select case when jsonb_typeof(cfg.model) = 'object' then cfg.model->>'dataSourceId'
                              else coalesce(
                                  nullif(btrim(cfg.destination->>'targetDataSourceId'), ''),
                                  nullif(btrim(cfg.destination->>'destinationDataSourceId'), ''),
                                  nullif(btrim(cfg.destination->>'dataSourceId'), '')
                              ) end as datasource,
                         case when jsonb_typeof(cfg.model) = 'object' then cfg.model->>'schemaName'
                              else cfg.destination->>'schema' end as configured_schema,
                         case when jsonb_typeof(cfg.model) = 'object' then cfg.model->>'environment'
                              else null end as environment,
                         case when jsonb_typeof(cfg.model) = 'object' then cfg.model->>'tableName'
                              else coalesce(
                                  nullif(btrim(cfg.source#>>'{_fileLanding,targetTable}'), ''),
                                  case jsonb_typeof(cfg.destination->'table')
                                    when 'string' then nullif(btrim(cfg.destination->>'table'), '')
                                    when 'array' then nullif(btrim(cfg.destination#>>'{table,0}'), '')
                                  end,
                                  nullif(btrim(revision.task_snapshot#>>'{tableMapping,0,target}'), ''),
                                  nullif(btrim(cfg.source#>>'{resources,0,targetTable}'), ''),
                                  nullif(btrim(cfg.source#>>'{resource,targetTable}'), ''),
                                  case jsonb_typeof(e.target_tables->0)
                                    when 'string' then e.target_tables->>0
                                    when 'object' then coalesce(e.target_tables#>>'{0,qualifiedName}', e.target_tables#>>'{0,name}')
                                  end
                              ) end as raw_table
              ) resolved
              join requested on requested.schema_name = case
                     when position('.' in resolved.raw_table) > 0
                         then btrim(split_part(resolved.raw_table, '.', 1), '" ')
                     else coalesce(nullif(btrim(resolved.configured_schema, '" '), ''), 'public')
                   end
               and requested.table_name = btrim(case
                     when position('.' in resolved.raw_table) > 0
                         then substr(resolved.raw_table, position('.' in resolved.raw_table) + 1)
                     else resolved.raw_table
                   end, '" ')
             where lower(e.status) = 'success'
               and e.end_time is not null and e.rows_written >= 0
               and e.batch_id ~ '^[A-Za-z0-9_.:-]{1,200}$'
               and lower(coalesce(task.status, '')) <> 'deleted'
               and (cast(:ownerDept as text) is null or task.owner_dept = :ownerDept)
               and lower(resolved.datasource) = :dataSourceId
               and (cast(:environment as text) is null or resolved.environment is null or resolved.environment = :environment)
        )
        select id from matching where batch_rank <= :candidateLimit
        order by end_time desc, id desc
        """, nativeQuery = true)
    List<Long> findCommittedBatchCandidates(
        @Param("dataSourceId") String dataSourceId,
        @Param("environment") String environment,
        @Param("schemas") String[] schemas,
        @Param("tables") String[] tables,
        @Param("ownerDept") String ownerDept,
        @Param("candidateLimit") int candidateLimit
    );

    @Query("select coalesce(max(e.id),0) from IngestionExecution e where lower(e.status) in ('running','cancel_requested') "
        + "and e.executionId like 'api-%'")
    long findMaxActiveNativeApiId();

    @Query("select e.id from IngestionExecution e where lower(e.status) in ('running','cancel_requested') "
        + "and e.executionId like 'api-%' and e.id > :afterId and e.id <= :throughId order by e.id asc")
    List<Long> findActiveNativeApiIds(@Param("afterId") long afterId, @Param("throughId") long throughId, Pageable pageable);

}
