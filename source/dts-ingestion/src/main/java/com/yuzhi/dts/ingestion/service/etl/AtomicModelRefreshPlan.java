package com.yuzhi.dts.ingestion.service.etl;

import com.yuzhi.dts.ingestion.domain.IngestionTask;
import java.util.*;

/** Server-generated staging for full replacement of an existing model table. */
final class AtomicModelRefreshPlan {
    private AtomicModelRefreshPlan() {}
    static boolean required(IngestionTask task) {
        return ModelTargetGuard.isBound(task) && "full_refresh".equalsIgnoreCase(task.getSyncMode())
            && !com.yuzhi.dts.ingestion.service.etl.api.ApiConnectorTypes.isApiSourceType(task.getSourceType());
    }
    static boolean required(IngestionTask task, com.yuzhi.dts.ingestion.domain.IngestionExecution execution) {
        return required(task) || (ManagedFileTargetBinding.candidate(task) && ManagedFileTargetBinding.get(execution) != null);
    }
    static String fileMarker(String bindingId, long executionId) {
        return "dts:file-refresh:" + UUID.fromString(bindingId) + ":" + executionId;
    }
    static String stageName(long executionId) {
        if(executionId<=0) throw new IllegalArgumentException("MODEL_REFRESH_EXECUTION_REQUIRED");
        return "_dts_model_refresh_"+executionId;
    }
    static String quote(String identifier) {
        if(identifier==null || identifier.isBlank() || identifier.indexOf(0)>=0)
            throw new IllegalArgumentException("MODEL_REFRESH_IDENTIFIER_REQUIRED");
        return "\""+identifier.replace("\"","\"\"")+"\"";
    }
    static String marker(String model, String physicalVersion, long executionId) {
        String safeVersion = (physicalVersion == null || physicalVersion.isBlank() || "null".equalsIgnoreCase(physicalVersion))
            ? "unpinned"
            : UUID.fromString(physicalVersion).toString();
        return "dts:model-refresh:" + UUID.fromString(model) + ":" + safeVersion + ":" + executionId;
    }
    static String preparationSql(Map<String,Object> binding, long executionId) {
        return preparationSql(binding, executionId, marker(Objects.toString(binding.get("modelSpecId"),null),
            Objects.toString(binding.get("physicalVersion"),null), executionId));
    }
    static String filePreparationSql(Map<String,Object> binding, long executionId) {
        return preparationSql(binding, executionId, fileMarker(Objects.toString(binding.get("bindingId"),null), executionId));
    }
    private static String preparationSql(Map<String,Object> binding, long executionId, String marker) {
        String schema=Objects.toString(binding.get("schemaName"),null),table=Objects.toString(binding.get("tableName"),null);
        String target=quote(schema)+"."+quote(table),stage=quote(schema)+"."+quote(stageName(executionId));
        if (stage.equals(target)) throw new IllegalArgumentException("MODEL_REFRESH_STAGE_TARGET_COLLISION");
        String stageLiteral = "'" + stage.replace("'", "''") + "'";
        String tag = "dts_refresh_" + executionId;
        while (target.contains("$" + tag + "$") || stage.contains("$" + tag + "$")) tag += "_";
        String delimiter = "$" + tag + "$";
        return "DO " + delimiter + " BEGIN IF to_regclass(" + stageLiteral + ") IS NOT NULL THEN "
            + "IF obj_description(to_regclass(" + stageLiteral + "),'pg_class') IS DISTINCT FROM '" + marker
            + "' THEN RAISE EXCEPTION 'MODEL_REFRESH_STAGE_COLLISION'; END IF; TRUNCATE TABLE " + stage
            + "; ELSE CREATE TABLE " + stage + " (LIKE " + target
            + " INCLUDING DEFAULTS INCLUDING IDENTITY INCLUDING GENERATED INCLUDING CONSTRAINTS); "
            + "COMMENT ON TABLE " + stage + " IS '" + marker + "'; END IF; END; " + delimiter;
    }
    static void configure(Map<String,Object> job, Map<String,Object> binding, Map<String,Object> context) {
        if(context==null || context.get("executionId")==null) return;
        long executionId=Long.parseLong(context.get("executionId").toString());
        configurePrepared(job,binding,context,preparationSql(binding,executionId));
    }
    static void configureFile(Map<String,Object> job, Map<String,Object> binding, Map<String,Object> context) {
        if(context==null || context.get("executionId")==null) return;
        long executionId=Long.parseLong(context.get("executionId").toString());
        configurePrepared(job,binding,context,filePreparationSql(binding,executionId));
    }
    @SuppressWarnings("unchecked")
    private static void configurePrepared(Map<String,Object> job, Map<String,Object> binding, Map<String,Object> context, String preparation) {
        if(context==null || context.get("executionId")==null) return;
        long executionId=Long.parseLong(context.get("executionId").toString());
        String stage=quote(Objects.toString(binding.get("schemaName"),null))+"."+quote(stageName(executionId));
        Map<String,Object> body=(Map<String,Object>)job.get("job");
        List<Map<String,Object>> contents=(List<Map<String,Object>>)body.get("content");
        if(contents.size()!=1) throw new IllegalArgumentException("MODEL_REFRESH_SINGLE_TARGET_REQUIRED");
        Map<String,Object> writer=(Map<String,Object>)contents.getFirst().get("writer");
        Map<String,Object> parameters=(Map<String,Object>)writer.get("parameter");
        if(!"postgresqlwriter".equals(writer.get("name"))) throw new IllegalArgumentException("MODEL_REFRESH_POSTGRES_REQUIRED");
        List<Map<String,Object>> connections=(List<Map<String,Object>>)parameters.get("connection");
        if(connections.size()!=1) throw new IllegalArgumentException("MODEL_REFRESH_SINGLE_TARGET_REQUIRED");
        BoundTargetJobMetadata.strip(job);
        connections.getFirst().put("table",List.of(stage));
        parameters.put("preSql",List.of(preparation));
        parameters.remove("postSql");
    }
}
