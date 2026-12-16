package com.yuzhi.dts.ingestion.service.etl;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ResCaseService {
    private final JdbcTemplate db;
    private final TransactionTemplate transaction;

    public ResCaseService(JdbcTemplate db, PlatformTransactionManager manager) {
        this.db = db;
        this.transaction = new TransactionTemplate(manager);
    }

    public record Project(UUID projectId, String name, String table, UUID modelId, UUID planId, String planName) {}

    public List<Project> projects(UUID datasource) {
        return db.query("""
            SELECT p.project_id,p.project_name,p.target_table,p.model_id,p.plan_id,p.plan_name
            FROM wind_res_project_target p
            WHERE p.target_datasource_id=? ORDER BY p.project_name,p.target_table
            """, (rs, i) -> new Project(rs.getObject(1, UUID.class),rs.getString(2),rs.getString(3),
                rs.getObject(4, UUID.class),rs.getObject(5, UUID.class),rs.getString(6)), datasource);
    }

    public Project requireProject(UUID datasource, String table) {
        return projects(datasource).stream().filter(p -> p.table().equals(table)).findFirst()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "请先在数据建模中配置 RES 源模型"));
    }

    public record Candidate(UUID caseId, String caseKey, UUID currentRevisionId, Integer version, String condition,
                            boolean pending, Long taskId) {}
    public record Suggestion(String caseKey, List<String> segments, String match, UUID existingCaseId,
                             UUID existingCurrentRevision, Long taskId) {}
    public record Revision(UUID revisionId, int version, UUID previousRevisionId, String status, String fileName,
                           String condition, Long taskId, Long executionId, Integer rows, String createdBy, String createdAt) {}

    public Map<String, Object> lookup(UUID datasource, String table, String name, String hash, String key,
                                      UUID history) {
        requireProject(datasource, table);
        String scope = datasource + ":" + table;
        if (history != null) {
            List<Revision> versions = db.query("""
                SELECT revision_id,revision_no,previous_revision_id,status,source_file_name,review->>'condition',
                       task_id,execution_id,row_count,created_by,created_at
                FROM wind_res_case_revision WHERE scope_key=? AND case_id=? ORDER BY revision_no DESC
                """, (r,i) -> new Revision(r.getObject(1,UUID.class),r.getInt(2),r.getObject(3,UUID.class),r.getString(4),
                    r.getString(5),r.getString(6),r.getLong(7),r.getObject(8,Long.class),r.getObject(9,Integer.class),
                    r.getString(10),r.getTimestamp(11).toInstant().toString()),scope,history);
            return Map.of("versions", versions);
        }
        if (name == null || !name.matches("(?i)[^/\\\\]{1,251}[.]res") || hash == null || !hash.matches("[a-f0-9]{64}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请核对文件名和摘要");
        }
        String stem = name.substring(0, name.length()-4);
        String query = key == null ? stem : key;
        List<Candidate> options = db.query("""
            SELECT c.case_id,c.case_key,c.current_revision_id,e.revision_no,c.condition_attrs->>'description',
                   a.status IN ('ACCEPTED','RUNNING','VERIFYING','VERIFIED'),coalesce(e.task_id,a.task_id)
              FROM wind_res_case c LEFT JOIN wind_res_case_revision e ON e.revision_id=c.current_revision_id
              LEFT JOIN LATERAL (SELECT status,task_id FROM wind_res_case_revision WHERE case_id=c.case_id
                                 ORDER BY revision_no DESC LIMIT 1) a ON true
             WHERE c.scope_key=? ORDER BY (c.case_key=?) DESC,c.case_key LIMIT 50
            """, (r,i) -> new Candidate(r.getObject(1,UUID.class),r.getString(2),r.getObject(3,UUID.class),
                r.getObject(4,Integer.class),r.getString(5),r.getBoolean(6),r.getObject(7,Long.class)),scope,query);
        var duplicate = db.query("""
            SELECT case_id,task_id FROM wind_res_case_revision
             WHERE scope_key=? AND file_sha256=? AND status NOT IN ('FAILED','CANCELLED')
            """, (r,i) -> new Suggestion(stem,segments(stem),"SAME_CONTENT",r.getObject(1,UUID.class),null,r.getLong(2)),scope,hash);
        Candidate exact = options.stream().filter(c -> c.caseKey().equals(query)).findFirst().orElse(null);
        Suggestion suggestion = duplicate.isEmpty() ? new Suggestion(stem, segments(stem), exact == null ? "NEW" : "SAME_NAME",
            exact == null ? null : exact.caseId(),exact == null ? null : exact.currentRevisionId(),exact == null ? null : exact.taskId())
            : duplicate.getFirst();
        return Map.of("cases", options, "suggestion", suggestion);
    }

    private static List<String> segments(String stem) {
        return stem.contains("_") ? Arrays.asList(stem.split("_",-1)) : List.of();
    }

    record Identity(UUID id, UUID current, int number) {}

    Identity lockCase(String scope, String key, String name, String actor, UUID selected, UUID expected) {
        if (selected == null) {
            String stem = name.substring(0, name.length()-4);
            db.update("""
                INSERT INTO wind_res_case (case_id,scope_key,case_key,source_file_name,name_segments,created_by)
                VALUES (?,?,?,?,CASE WHEN strpos(?, '_')>0 THEN to_jsonb(string_to_array(?, '_')) ELSE '[]'::jsonb END,?)
                ON CONFLICT (scope_key,case_key) DO NOTHING
                """, UUID.randomUUID(),scope,key,name,stem,stem,actor);
        }
        var matches = db.query("""
            SELECT c.case_id,c.current_revision_id,1+coalesce((
                SELECT max(revision_no) FROM wind_res_case_revision WHERE case_id=c.case_id),0)
            FROM wind_res_case c WHERE scope_key=? AND case_key=? FOR UPDATE
            """, (r,i) -> new Identity(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getInt(3)),scope,key);
        if (matches.isEmpty() || (selected != null && !selected.equals(matches.getFirst().id()))) throw conflict();
        Identity item = matches.getFirst();
        if (item.current() != null && selected == null) {
            throw new IllegalStateException("CASE_ALREADY_EXISTS: 请关联已有算例或修改算例标识");
        }
        if (!java.util.Objects.equals(expected,item.current())) throw conflict();
        return item;
    }

    static IllegalStateException conflict() {
        return new IllegalStateException("RES_REVISION_CONFLICT: 当前版本或待处理修订已变化，请重新核对");
    }

    void requireCurrent(UUID revision) {
        if (db.queryForList("""
            SELECT c.case_id FROM wind_res_case c JOIN wind_res_case_revision r USING(case_id)
            WHERE r.revision_id=? AND c.current_revision_id IS NOT DISTINCT FROM r.previous_revision_id FOR UPDATE OF c
            """, UUID.class, revision).isEmpty()) throw conflict();
    }

    // A target commit can precede a metadata outage. Both the normal path and reconciliation use this transaction.
    void activate(UUID revision, long execution, int rows, java.math.BigDecimal start, java.math.BigDecimal end) {
        transaction.executeWithoutResult(tx -> {
            requireCurrent(revision);
            db.update("""
                UPDATE wind_res_case_revision old SET status='SUPERSEDED', updated_at=now(), lock_version=old.lock_version+1
                FROM wind_res_case_revision next WHERE next.revision_id=? AND old.revision_id=next.previous_revision_id
                AND old.case_id=next.case_id AND old.status='EFFECTIVE'
                """, revision);
            if (db.update("""
                UPDATE wind_res_case_revision SET status='EFFECTIVE',row_count=?,start_time_s=?,end_time_s=?,
                       effective_at=now(),failure_code=NULL,failure_message=NULL,updated_at=now(),lock_version=lock_version+1
                WHERE revision_id=? AND execution_id=? AND status IN ('RUNNING','VERIFYING','VERIFIED')
                  AND EXISTS (SELECT 1 FROM wind_res_quality_report q
                    WHERE q.revision_id=wind_res_case_revision.revision_id AND q.status IN ('PASSED','LEGACY_VERIFIED'))
                """, rows,start,end,revision,execution) != 1) throw conflict();
            if (db.update("""
                UPDATE wind_res_case c SET current_revision_id=r.revision_id,lock_version=c.lock_version+1,updated_at=now(),
                  condition_confirmed=trim(r.review->>'condition')<>'',
                  condition_attrs=CASE WHEN trim(r.review->>'condition')='' THEN '{}'::jsonb
                    ELSE jsonb_build_object('description',trim(r.review->>'condition')) END
                FROM wind_res_case_revision r WHERE c.case_id=r.case_id AND r.revision_id=?
                  AND c.current_revision_id IS NOT DISTINCT FROM r.previous_revision_id
                """, revision) != 1) throw conflict();
        });
    }
}
