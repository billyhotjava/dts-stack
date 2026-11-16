package com.yuzhi.dts.platform.service.etl;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Built from services/dts-dbt/macros; runtime trust comes from the immutable JAR copy. */
public final class ManagedDbtDataMaterialization {
    private static final String PATH="macros/dts_data_run.sql";
    private static final DbtScopedProjectService.CandidateArtifact ARTIFACT=load();
    private ManagedDbtDataMaterialization() {}
    public static DbtScopedProjectService.CandidateArtifact artifact() { return ARTIFACT; }
    public static boolean matches(DbtScopedProjectService.CandidateArtifact value) {
        return PATH.equals(value.path()) && ARTIFACT.contentChecksum().equals(value.contentChecksum()) && ARTIFACT.content().equals(value.content());
    }
    private static DbtScopedProjectService.CandidateArtifact load() {
        try(var input=ManagedDbtDataMaterialization.class.getResourceAsStream("/dbt-runtime/dts_data_run.sql")) {
            if(input==null) throw new IllegalStateException("Managed data materialization is missing from the delivery");
            byte[] bytes=input.readNBytes(65537);
            if(bytes.length==0 || bytes.length>65536) throw new IllegalStateException("Managed data materialization has an invalid size");
            return new DbtScopedProjectService.CandidateArtifact(PATH,HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)),
                new String(bytes,StandardCharsets.UTF_8),null,null);
        } catch(IOException | NoSuchAlgorithmException failure) { throw new IllegalStateException("Unable to load the managed data materialization",failure); }
    }
}
