package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class ResCatalogService {
    private final JdbcTemplate db;
    private final ResCaseService cases;
    private final ObjectMapper mapper;

    public ResCatalogService(JdbcTemplate db, ResCaseService cases, ObjectMapper mapper) {
        this.db = db;
        this.cases = cases;
        this.mapper = mapper;
    }

    public JsonNode list(UUID source, String table) throws JsonProcessingException {
        cases.requireProject(source, table);
        String json = db.queryForObject("""
            SELECT json_build_object('items', coalesce(json_agg(json_build_object(
                'caseId', case_id, 'caseKey', case_key, 'revisionId', revision_id, 'taskId', task_id,
                'version', revision_no, 'condition', coalesce(review->>'condition',''),
                'fileName', source_file_name, 'rows', row_count,
                'startTime', start_time_s::text, 'endTime', end_time_s::text,
                'annotations', coalesce(review->'annotations','{}'::jsonb), 'segments', name_segments,
                'templateVersion', template_version, 'dictionaryVersion', dictionary_version,
                'summary', summary
            ) ORDER BY case_key, case_id), '[]'::json))::text
              FROM ads_wind_res_screen_case
             WHERE scope_key=? AND target_datasource_id=? AND target_table=?
            """, String.class, source + ":" + table, source, table);
        return mapper.readTree(json);
    }
}
