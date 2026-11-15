package com.yuzhi.dts.platform.service.modeling;
import java.nio.file.*;
import java.net.*;
import java.util.*;
import java.lang.reflect.*;

public final class F3CompilerGoldenProbe {
    static final String COMPILER = "com.yuzhi.dts.platform.service.modeling.ModelingDbtCompiler";
    static int count;
    static final List<String> hashes = new ArrayList<>();
    static void compare(Object projection, Class<?> type) throws Exception {
        ModelingDbtCompiler.CompiledArtifacts actual = type == ModelingCompilerContract.CompilerModel.class
            ? ModelingDbtCompiler.compile((ModelingCompilerContract.CompilerModel) projection)
            : ModelingDbtCompiler.compile((ModelSpecCompilerProjection.ImplementationProjection) projection);
        var digest = java.security.MessageDigest.getInstance("SHA-256");
        digest.update(actual.outputDirectory().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        new TreeMap<>(actual.files()).forEach((path, value) -> digest.update((path.length() + ":" + path + value.length() + ":" + value).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        hashes.add(java.util.HexFormat.of().formatHex(digest.digest()));
        count++;
    }
    static ModelSpecCompilerProjection.ImplementationProjection withSettings(Map<String,Object> settings) {
        var p = ModelDeduplicationCompilationTest.projection(ModelDeduplicationCompilationTest.rule());
        return new ModelSpecCompilerProjection.ImplementationProjection(p.model(),p.tenantId(),p.modelChecksum(),p.implementationRevision(),p.implementationChecksum(),p.dbtUniqueId(),p.inputMode(),p.inputs(),p.fieldMappings(),settings,p.materialization(),p.typedFields());
    }
    public static void main(String[] args) throws Exception {
        compare(PjmModelingFixture.projectNode().compilerModel(), ModelingCompilerContract.CompilerModel.class);
        for (boolean dedup : List.of(false,true)) {
            Map<String,Object> settings = new LinkedHashMap<>(Map.of("targetPhysicalName","payment","loadStrategy","FULL"));
            if (dedup) settings.put("deduplicateBy",List.of("record_id"));
            compare(withSettings(settings),ModelSpecCompilerProjection.ImplementationProjection.class);
            settings.put("casts",Map.of("amount","decimal","batch_time","timestamp"));
            compare(withSettings(settings),ModelSpecCompilerProjection.ImplementationProjection.class);
            settings.put("filters",List.of(Map.of("field","amount","operator","BETWEEN","valueType","NUMBER","value",List.of(10,30)),Map.of("field","record_id","operator","NE","valueType","STRING","value","O'Reilly")));
            compare(withSettings(settings),ModelSpecCompilerProjection.ImplementationProjection.class);
            settings.put("filters",List.of(Map.of("field","batch_time","operator","GTE","valueType","TIMESTAMP","value","2026-11-01T00:00:00Z")));
            compare(withSettings(settings),ModelSpecCompilerProjection.ImplementationProjection.class);
        }
        if (args.length > 0 && args[0].equals("old")) {System.out.println("{\"cases\":[\"" + String.join("\",\"", hashes) + "\"]}"); return;}
        String sql=ModelingDbtCompiler.compile(ModelDeduplicationCompilationTest.projection(ModelDeduplicationCompilationTest.rule())).files().get("stg_payment.sql");
        sql=sql.substring(sql.indexOf('\n')+1).replace("{{ ref('stg_payment') }}","f3_payment");
        String input="create temp table f3_payment(record_id text, amount numeric(18,2), batch_time timestamp, row_id text);\ninsert into f3_payment values ('A',10,'2026-11-01','old'),('A',20,'2026-11-02','b'),('A',25,'2026-11-02','a'),('B',5,null,'d'),('B',7,'2026-11-01','c');\n";
        String check="do $$ begin if (select count(*) from f3_result) <> 2 or (select sum(amount) from f3_result) <> 32 or (select row_id from f3_result where record_id='A') <> 'a' then raise exception 'deterministic selection mismatch'; end if; end $$;\n";
        String script="begin;\n"+input+"create temp table f3_result as "+sql+";\n"+check+"create temp table f3_reversed as select * from f3_payment order by row_id desc; truncate f3_payment; insert into f3_payment select * from f3_reversed; drop table f3_result; create temp table f3_result as "+sql+";\n"+check+"rollback;\n";
        Files.writeString(Path.of("/probe/ordered-dedup.sql"),script);
        System.out.println("{\"cases\":[\"" + String.join("\",\"", hashes) + "\"]}");
    }
}
