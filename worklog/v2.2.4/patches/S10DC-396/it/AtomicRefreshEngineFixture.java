package com.yuzhi.dts.ingestion.service.etl;
import java.util.*;
import java.nio.charset.StandardCharsets;
/** Prints the production-generated scratch SQL for an isolated, credential-free engine fixture. */
public final class AtomicRefreshEngineFixture {
    public static void main(String[] args) {
        Map<String,Object> parameters=new LinkedHashMap<>();
        parameters.put("connection",List.of(new LinkedHashMap<>(Map.of("table",List.of("ods_probe")))));
        Map<String,Object> job=Map.of("job",Map.of("content",List.of(Map.of("writer",Map.of("name","postgresqlwriter","parameter",parameters)))));
        AtomicModelRefreshPlan.configure(job,Map.of("schemaName",args[0],"tableName","ods_probe",
            "modelSpecId","10000000-0000-0000-0000-000000000396",
            "physicalVersion","20000000-0000-0000-0000-000000000396"),Map.of("executionId","396"));
        System.out.println(Base64.getEncoder().encodeToString(parameters.get("preSql").toString().substring(1,parameters.get("preSql").toString().length()-1).getBytes(StandardCharsets.UTF_8)));
    }
}
