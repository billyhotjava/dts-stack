package com.yuzhi.dts.ingestion.service.etl;

import com.yuzhi.dts.ingestion.domain.IngestionTask;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import org.springframework.stereotype.Component;

/** Checks the actual final JDBC writer even when legacy file tasks skip automatic provisioning. */
@Component
public class ManagedModelWriterGuard {
    private final JdbcMetadataService metadata;
    private final ModelTargetGuard targets;
    public ManagedModelWriterGuard(JdbcMetadataService metadata,ModelTargetGuard targets) {this.metadata=metadata;this.targets=targets;}
    public void requireAllowed(IngestionTask task,Map<String,Object> job) {
        if(task==null) throw new IllegalStateException("MODEL_INGESTION_TASK_REQUIRED");
        if(!(job.get("job") instanceof Map<?,?> body) || !(body.get("content") instanceof List<?> contents) || contents.size()>100)
            throw new IllegalStateException("MODEL_INGESTION_JOB_INVALID");
        for(Object item:contents) {
            if(!(item instanceof Map<?,?> content) || !(content.get("writer") instanceof Map<?,?> writer) ||
                !(writer.get("parameter") instanceof Map<?,?> p)) throw new IllegalStateException("MODEL_INGESTION_JOB_INVALID");
            String name=String.valueOf(writer.get("name")).toLowerCase(java.util.Locale.ROOT);
            if(!name.contains("postgres") && !name.contains("rdbms")) continue;
            List<String> tables=new ArrayList<>();String url=text(p.get("jdbcUrl"));
            Object connections=p.get("connection");
            if(connections instanceof List<?> list) {
                if(list.size()!=1 || !(list.getFirst() instanceof Map<?,?> c)) throw new IllegalStateException("MODEL_INGESTION_CONNECTION_AMBIGUOUS");
                Object raw=c.get("jdbcUrl");
                url=raw instanceof List<?> urls && urls.size()==1?text(urls.getFirst()):text(raw);
                tableNames(c.get("table"),tables);
            }
            if(tables.isEmpty())tableNames(p.get("table"),tables);
            if(url==null || !url.startsWith("jdbc:postgresql:")) continue;
            if(tables.isEmpty() || tables.size()>100)throw new IllegalStateException("MODEL_INGESTION_TARGET_IDENTITY_REQUIRED");
            var info=new JdbcMetadataService.JdbcConnectionInfo(url,text(p.get("username")),text(p.get("password")),"org.postgresql.Driver",null,Map.of());
            try(var connection=metadata.openConnection(info)) {
                for(String table:tables) {
                    String[] parts=table.replace("\"","").split("\\.",-1);
                    String schema=parts.length==2?parts[0]:connection.getSchema();
                    String identifier=parts.length==2?parts[1]:parts[0];
                    if(parts.length>2 || schema==null || !schema.matches("[A-Za-z_][A-Za-z0-9_]{0,62}") ||
                        !identifier.matches("[A-Za-z_][A-Za-z0-9_]{0,62}"))throw new IllegalStateException("MODEL_INGESTION_TARGET_IDENTITY_REQUIRED");
                    if(ModelTargetGuard.isBound(task)) {
                        targets.validate(task,connection,schema,identifier,metadata.getTableColumns(info,table));
                        BoundTargetJobMetadata.strip(job);
                    } else targets.requireUnboundAllowed(task,connection,schema,identifier);
                }
            }catch(Exception e){throw new IllegalStateException("MODEL_INGESTION_TARGET_POLICY_FAILED：请确认目标绑定和受管表保护",e);}
        }
    }
    private static String text(Object value){return value==null?null:value.toString();}
    private static void tableNames(Object value,List<String> result) {
        if(value instanceof List<?> list)list.forEach(v->result.add(String.valueOf(v)));
        else if(value instanceof String name && !name.isBlank())result.add(name);
    }
}
