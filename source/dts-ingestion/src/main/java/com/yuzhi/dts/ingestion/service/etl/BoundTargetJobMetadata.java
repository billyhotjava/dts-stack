package com.yuzhi.dts.ingestion.service.etl;

import java.util.List;
import java.util.Map;

/** Metadata never reaches Addax; bound jobs cannot run caller-supplied pre/post SQL. */
final class BoundTargetJobMetadata {
    private BoundTargetJobMetadata() {}
    static void strip(Map<String,Object> job) {
        Object root=job.get("job");
        if (!(root instanceof Map<?,?> body) || !(body.get("content") instanceof List<?> contents)) throw new IllegalStateException("MODEL_INGESTION_JOB_INVALID");
        for(Object item:contents) {
            if (!(item instanceof Map<?,?> content) || !(content.get("writer") instanceof Map<?,?> writer) ||
                !(writer.get("parameter") instanceof Map<?,?> parameters)) throw new IllegalStateException("MODEL_INGESTION_JOB_INVALID");
            for(String key:List.of("preSql","postSql")) {
                Object sql=parameters.get(key);
                if(sql!=null && !sql.toString().isBlank() && !sql.toString().equals("[]")) throw new IllegalStateException("MODEL_INGESTION_CUSTOM_SQL_FORBIDDEN");
            }
            parameters.remove("modelTarget");
        }
    }
}
