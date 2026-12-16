package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.service.etl.ResFileParser.Channel;
import com.yuzhi.dts.ingestion.service.etl.ResFileParser.Profile;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ResQualityService {
    private static final ObjectMapper JSON = new ObjectMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    private final JdbcTemplate db;
    private final FileUploadService files;
    private final ManagedOdsTableWriter targets;
    private final FileSourceRowService rows;

    public ResQualityService(JdbcTemplate db, FileUploadService files, ManagedOdsTableWriter targets, FileSourceRowService rows) {
        this.db = db;
        this.files = files;
        this.targets = targets;
        this.rows = rows;
    }

    // Registration and the report share a transaction. Retry may complete a legacy report but never replace a snapshot.
    static void record(JdbcTemplate db, UUID revision, Profile profile) {
        db.update("""
            INSERT INTO wind_res_quality_report(revision_id,rule_version,status,profile)
            VALUES (?,'RES-01-Q1','PASSED',?::jsonb)
            ON CONFLICT (revision_id) DO UPDATE SET rule_version=excluded.rule_version,status=excluded.status,
                profile=excluded.profile,checked_at=now() WHERE wind_res_quality_report.status='LEGACY_PENDING'
            """, revision, JSON.valueToTree(profile).toString());
    }

    private record Snapshot(long taskId, UUID revisionId, String caseKey, String fileId, String fileSha256, String fileName,
                            String templateVersion, String dictionaryVersion, String ruleVersion, String qualityStatus,
                            UUID targetDataSourceId, String targetTable, Long executionId, UUID batchId, String status,
                            boolean effective, String profile, String coverage, Instant checkedAt) {}

    private Snapshot snapshot(long taskId, UUID revision, String actor) {
        return db.query("""
            SELECT r.*,c.case_key,q.rule_version,q.status AS quality_status,q.profile,q.checked_at,
                   v.revision_id IS NOT NULL AS effective
            FROM wind_res_case_revision r JOIN wind_res_case c USING(case_id,scope_key)
            JOIN wind_res_project_target p ON p.target_datasource_id=r.target_datasource_id AND p.target_table=r.target_table
            JOIN wind_res_project_member m ON p.project_id=m.project_id AND m.login=?
            JOIN wind_res_quality_report q ON q.revision_id=r.revision_id
            LEFT JOIN wind_res_effective_revision v ON v.revision_id=r.revision_id
            WHERE r.task_id=? AND r.revision_id=?
            """, (rs, i) -> new Snapshot(taskId,revision,rs.getString("case_key"),rs.getString("file_id"),
                rs.getString("file_sha256"),rs.getString("source_file_name"),rs.getString("template_version"),
                rs.getString("dictionary_version"),rs.getString("rule_version"),rs.getString("quality_status"),
                rs.getObject("target_datasource_id",UUID.class),rs.getString("target_table"),
                rs.getObject("execution_id",Long.class),rs.getObject("batch_id",UUID.class),rs.getString("status"),
                rs.getBoolean("effective"),rs.getString("profile"),rs.getString("coverage"),
                rs.getTimestamp("checked_at").toInstant()), actor,taskId,revision)
            .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN,"无权查看该修订"));
    }

    private Profile readProfile(Snapshot s) {
        try {
            if (s.profile() != null) return JSON.readValue(s.profile(), Profile.class);
            // Older revisions had coverage and version seals but no per-channel snapshot.
            var config = JSON.createObjectNode();
            config.putObject("_resCase").put("templateVersion",s.templateVersion())
                .put("dictionaryVersion",s.dictionaryVersion()).set("coverage",JSON.readTree(s.coverage()));
            return files.inspectManagedUpload(s.fileId(),s.fileSha256(),(upload,plain) -> {
                var parsed = ResFileParser.parse(plain,"RES",0);
                config.set("_fileColumns",JSON.valueToTree(parsed.columns()));
                ResSeriesWriter.checkProfile(parsed.profile(),config);
                return parsed.profile();
            });
        } catch (JsonProcessingException | IllegalArgumentException | IllegalStateException e) {
            if (e.getMessage() != null && e.getMessage().startsWith("FILE_CHECKSUM_MISMATCH")) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,"原件摘要已变化",e);
            }
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"修订质量统计不可用",e);
        }
    }

    public record Finding(String ruleCode, String variable, int sourceLine, String severity, String kind) {}
    public record Review(@NotBlank @Pattern(regexp = "Q06") String ruleCode,
                         @NotBlank @Size(max = 128) String variable, @Positive int sourceLine,
                         @NotBlank @Pattern(regexp = "ACKNOWLEDGED|INVESTIGATE") String decision,
                         @NotBlank @Size(max = 500) String comment) {}
    public record History(long id, String ruleCode, String variable, int sourceLine, String decision,
                          String comment, String reviewedBy, Instant reviewedAt) {}
    public record Check(String ruleCode, String severity) {}
    public record Report(long taskId, UUID revisionId, String caseKey, String fileName, String fileSha256,
                         String templateVersion, String dictionaryVersion, String ruleVersion, String qualityStatus,
                         UUID targetDataSourceId, String targetTable, Long executionId, UUID batchId, String status,
                         boolean effective, int rowCount, int firstDataLine, BigDecimal startTime, BigDecimal endTime,
                         List<Channel> channels, List<ResFileParser.Variable> notProvided, List<Check> checks,
                         List<Finding> findings, List<History> reviews, Instant checkedAt) {}

    private static List<Finding> findings(Profile profile) {
        return profile.channels().stream().filter(c -> c.min() == c.max())
            .map(c -> new Finding("Q06",c.variable().code(),profile.firstDataLine(),"INFO",
                c.zeros() == c.count() ? "ALL_ZERO" : "CONSTANT")).toList();
    }

    public Report report(long taskId, UUID revision, String actor) {
        var s = snapshot(taskId,revision,actor);
        var profile = readProfile(s);
        var findings = findings(profile);
        var reviews = db.query("""
            SELECT * FROM wind_res_quality_review WHERE revision_id=? ORDER BY id DESC
            """, (rs,i) -> new History(rs.getLong("id"),rs.getString("rule_code"),rs.getString("variable"),
                rs.getInt("source_line"),rs.getString("decision"),rs.getString("comment"),rs.getString("reviewed_by"),
                rs.getTimestamp("reviewed_at").toInstant()),revision);
        // Q01–Q05 are prerequisites of registration, including the manual coverage confirmation.
        var checks = List.of(new Check("Q01","PASS"),new Check("Q02","PASS"),new Check("Q03","PASS"),
            new Check("Q04","PASS"),new Check("Q05","PASS"),new Check("Q06",findings.isEmpty() ? "PASS" : "INFO"));
        return new Report(taskId,revision,s.caseKey(),s.fileName(),s.fileSha256(),s.templateVersion(),s.dictionaryVersion(),
            s.ruleVersion(),s.qualityStatus(),s.targetDataSourceId(),s.targetTable(),s.executionId(),s.batchId(),s.status(),
            s.effective(),profile.rowCount(),profile.firstDataLine(),profile.startTime(),profile.endTime(),profile.channels(),
            profile.notProvided(),checks,findings,reviews,s.checkedAt());
    }

    @Transactional
    public History review(long taskId, UUID revision, String actor, Review review) {
        var s = snapshot(taskId,revision,actor);
        if (findings(readProfile(s)).stream().noneMatch(f -> f.ruleCode().equals(review.ruleCode())
            && f.variable().equals(review.variable()) && f.sourceLine() == review.sourceLine())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"复核项与质量报告不匹配");
        }
        return db.queryForObject("""
            INSERT INTO wind_res_quality_review(revision_id,rule_code,variable,source_line,decision,comment,reviewed_by)
            VALUES (?,?,?,?,?,?,?) RETURNING id, reviewed_at
            """, (rs,i) -> new History(rs.getLong(1),review.ruleCode(),review.variable(),review.sourceLine(),
                review.decision(),review.comment().strip(),actor,rs.getTimestamp(2).toInstant()),revision,review.ruleCode(),
            review.variable(),review.sourceLine(),review.decision(),review.comment().strip(),actor);
    }

    public record Source(long taskId, UUID revisionId, int sourceLine, String variable, String unit, int sourceColumn,
                         String raw, String parsed, String timeS, long executionId) {}

    private static Channel channel(Profile profile, String code) {
        return profile.channels().stream().filter(c -> c.variable().code().equals(code)).findFirst()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,"未提供该变量"));
    }

    public Source source(long taskId, UUID revision, String actor, int line, String variable) {
        var s = snapshot(taskId,revision,actor);
        if ((!s.effective() && !"SUPERSEDED".equals(s.status())) || s.executionId() == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"无已核对的入库记录");
        }
        var profile = readProfile(s);
        if (line < profile.firstDataLine() || line - profile.firstDataLine() >= profile.rowCount()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"超出原始数据行范围");
        }
        var selected = channel(profile,variable);
        var time = channel(profile,"Time");
        FileSourceRowService.SourceRow row;
        try {
            row = rows.lookup(new FileSourceRowService.Request(s.fileId(),s.fileSha256(),line,null,null));
        } catch (NoSuchElementException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"原始行不存在",e);
        } catch (IllegalStateException e) {
            if (e.getMessage() != null && e.getMessage().startsWith("FILE_CHECKSUM_MISMATCH")) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,"原件摘要已变化",e);
            }
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"暂时无法核对原件",e);
        }
        int x = selected.sourceColumn() - 1;
        int t = time.sourceColumn() - 1;
        if (!"RES_PHYSICAL_LINE".equals(row.rowNumberKind()) || row.rowNumber() != line
            || !row.fileId().equals(s.fileId()) || !row.fileChecksum().equals(s.fileSha256())
            || !row.headerCells().get(t).value().equals("Time") || !row.headerCells().get(x).value().equals(variable)) {
            throw conflict();
        }
        String raw = row.cells().get(x).value();
        BigDecimal timeS = new BigDecimal(row.cells().get(t).value().strip());
        if (timeS.compareTo(profile.startTime().add(BigDecimal.valueOf(line - profile.firstDataLine(),1))) != 0) throw conflict();
        String parsed = target(s,selected.variable().field(),line,timeS,raw);
        return new Source(taskId,revision,line,variable,selected.variable().unit(),x+1,raw,parsed,timeS.toPlainString(),s.executionId());
    }

    private Connection open(UUID datasource) {
        try {
            return targets.openTargetConnection(datasource);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"无法连接已授权的目标",e);
        }
    }

    private String target(Snapshot s, String field, int line, BigDecimal time, String raw) {
        if (!ResFileParser.fields().contains(field) || !s.targetTable().matches("[a-z_][a-z0-9_]{0,62}[.][a-z_][a-z0-9_]{0,62}")) {
            throw conflict();
        }
        var sql = """
            SELECT %s FROM %s WHERE revision_id=? AND source_line=? AND time_s=?
              AND _dts_task_id=? AND _dts_execution_id=? AND _dts_file_id=? AND _dts_file_sha256=?
              AND _dts_batch_id IS NOT DISTINCT FROM ?
            """.formatted(field,s.targetTable());
        try (var connection = open(s.targetDataSourceId()); var query = connection.prepareStatement(sql)) {
            query.setObject(1,s.revisionId());
            query.setInt(2,line);
            query.setBigDecimal(3,time);
            query.setLong(4,s.taskId());
            query.setLong(5,s.executionId());
            query.setString(6,s.fileId());
            query.setString(7,s.fileSha256());
            query.setObject(8,s.batchId());
            try (var result = query.executeQuery()) {
                if (!result.next() || result.getObject(1) == null) throw conflict();
                String parsed = result.getString(1);
                if ("time_s".equals(field) ? time.compareTo(result.getBigDecimal(1)) != 0
                    : Double.parseDouble(raw.strip()) != result.getDouble(1)) throw conflict();
                return parsed;
            }
        } catch (SQLException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"无法核对入库明细",e);
        }
    }

    private static ResponseStatusException conflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT,"入库记录与原文件不一致");
    }
}
