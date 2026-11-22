package com.yuzhi.dts.platform.service.etl;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/**
 * Built from services/dts-dbt/macros; structure-build runtime trust comes from the immutable JAR copies.
 */
public final class ManagedDbtStructureMaterialization {

    public static final String STRUCTURE_CREATE_PATH = "macros/dts_structure_create.sql";
    public static final String SCHEMA_ONLY_PATH = "macros/dts_schema_only.sql";
    public static final String EMPTY_REF_PATH = "macros/dts_empty_ref.sql";

    private static final DbtScopedProjectService.CandidateArtifact STRUCTURE_CREATE = load(
        STRUCTURE_CREATE_PATH,
        "/dbt-runtime/dts_structure_create.sql"
    );
    private static final DbtScopedProjectService.CandidateArtifact SCHEMA_ONLY = load(
        SCHEMA_ONLY_PATH,
        "/dbt-runtime/dts_schema_only.sql"
    );
    private static final DbtScopedProjectService.CandidateArtifact EMPTY_REF = load(
        EMPTY_REF_PATH,
        "/dbt-runtime/dts_empty_ref.sql"
    );
    private static final List<DbtScopedProjectService.CandidateArtifact> STRUCTURE_BUILD_ARTIFACTS = List.of(
        STRUCTURE_CREATE,
        SCHEMA_ONLY,
        EMPTY_REF
    );

    private ManagedDbtStructureMaterialization() {}

    public static DbtScopedProjectService.CandidateArtifact structureCreate() {
        return STRUCTURE_CREATE;
    }

    public static DbtScopedProjectService.CandidateArtifact schemaOnly() {
        return SCHEMA_ONLY;
    }

    public static DbtScopedProjectService.CandidateArtifact emptyRef() {
        return EMPTY_REF;
    }

    public static List<DbtScopedProjectService.CandidateArtifact> structureBuildArtifacts() {
        return STRUCTURE_BUILD_ARTIFACTS;
    }

    public static boolean matchesStructureCreate(String content) {
        return STRUCTURE_CREATE.content().equals(content);
    }

    public static boolean matchesSchemaOnly(String content) {
        return SCHEMA_ONLY.content().equals(content);
    }

    public static boolean matchesEmptyRef(String content) {
        return EMPTY_REF.content().equals(content);
    }

    public static void installToWorkspace(Path workspace) throws IOException {
        for (DbtScopedProjectService.CandidateArtifact macro : STRUCTURE_BUILD_ARTIFACTS) {
            Path target = workspace.resolve(macro.path());
            Files.createDirectories(target.getParent());
            Files.writeString(target, macro.content(), StandardCharsets.UTF_8);
        }
    }

    private static DbtScopedProjectService.CandidateArtifact load(String path, String resource) {
        try (var input = ManagedDbtStructureMaterialization.class.getResourceAsStream(resource)) {
            if (input == null) {
                throw new IllegalStateException("Managed structure materialization is missing from the delivery: " + resource);
            }
            byte[] bytes = input.readNBytes(65537);
            if (bytes.length == 0 || bytes.length > 65536) {
                throw new IllegalStateException("Managed structure materialization has an invalid size: " + resource);
            }
            return new DbtScopedProjectService.CandidateArtifact(
                path,
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)),
                new String(bytes, StandardCharsets.UTF_8),
                null,
                null
            );
        } catch (IOException | NoSuchAlgorithmException failure) {
            throw new IllegalStateException("Unable to load managed structure materialization: " + resource, failure);
        }
    }
}
