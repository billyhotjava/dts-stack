package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationSourceAvailabilityGuard.PinnedSourceDefinition;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ImportedDbtSourceDefinitionsTest {

    private static final UUID PROJECT_INFO = UUID.fromString("d7ef4713-4743-4614-966d-4f780ab0921d");
    private static final UUID NODE_PLAN = UUID.fromString("8dbe1c5b-e111-4b40-81d6-7d78924d4d04");
    private static final List<PinnedSourceDefinition> PINS = List.of(
        new PinnedSourceDefinition(PROJECT_INFO, "v1", "public", "public", "ods_eqp_project_info"),
        new PinnedSourceDefinition(NODE_PLAN, "v1", "public", "public", "ods_eqp_node_plan")
    );

    @Test
    void rendersPinnedPhysicalRelationsIntoOneDefinitionFile() {
        List<CandidateArtifactEntry> entries = List.of(
            entry("model.pm.biz_dwd_eqp_device", sql("models/dwd/biz_dwd_eqp_device.sql"), stored("pm_ods_eqp", "eqp_project_info", PROJECT_INFO)),
            entry(
                "model.pm.biz_dwd_eqp_milestone",
                stored("pm_ods_eqp", "eqp_project_info", PROJECT_INFO),
                stored("pm_ods_eqp", "eqp_node_plan", NODE_PLAN)
            )
        );

        List<CandidateArtifactEntry> attached = ImportedDbtSourceDefinitions.attach(entries, PINS, Set.of());

        assertThat(attached.get(1).artifacts()).isEmpty();
        assertThat(attached.getFirst().artifacts())
            .extracting(CandidateArtifact::path)
            .containsExactly("models/dwd/biz_dwd_eqp_device.sql", "models/_dts_import_sources.yml");
        CandidateArtifact rendered = attached.getFirst().artifacts().get(1);
        assertThat(rendered.content()).isEqualTo(
            """
            version: 2
            sources:
              - name: pm_ods_eqp
                schema: public
                tables:
                  - name: eqp_node_plan
                    identifier: ods_eqp_node_plan
                    meta:
                      dts_source_binding_id: 8dbe1c5b-e111-4b40-81d6-7d78924d4d04
                  - name: eqp_project_info
                    identifier: ods_eqp_project_info
                    meta:
                      dts_source_binding_id: d7ef4713-4743-4614-966d-4f780ab0921d
            """
        );
        assertThat(rendered.contentChecksum()).isEqualTo(sha256(rendered.content()));
    }

    @Test
    void workspaceAndPinnedPhysicalDefinitionsWin() {
        List<CandidateArtifactEntry> entries = List.of(
            entry(
                "model.pm.biz_dwd_budget_v2",
                stored("pm_ods_v2", "budget_v2", PROJECT_INFO),
                stored("public", "ods_eqp_node_plan", NODE_PLAN)
            )
        );

        List<CandidateArtifactEntry> attached = ImportedDbtSourceDefinitions.attach(entries, PINS, Set.of("pm_ods_v2.budget_v2"));

        assertThat(attached.getFirst().artifacts()).isEmpty();
    }

    @Test
    void entriesWithoutImportedSourcesAreUnchanged() {
        List<CandidateArtifactEntry> entries = List.of(entry("model.pm.a", sql("models/a.sql")));

        assertThat(ImportedDbtSourceDefinitions.attach(entries, PINS, Set.of())).isEqualTo(entries);
    }

    @Test
    void failsClosedWhenTheBindingIsNotPinned() {
        UUID unpinned = UUID.fromString("00000000-0000-0000-0000-000000000001");
        List<CandidateArtifactEntry> entries = List.of(entry("model.pm.a", stored("pm_ods_eqp", "eqp_payment_plan", unpinned)));

        assertThatThrownBy(() -> ImportedDbtSourceDefinitions.attach(entries, PINS, Set.of()))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, failure ->
                assertThat(failure.code()).isEqualTo("MATERIALIZATION_SOURCE_MISSING")
            );
    }

    @Test
    void rejectsDefinitionsThatAreNotPlatformGenerated() {
        String tampered = "version: 2\nsources:\n  - name: pm_ods_eqp\n    schema: secret\n    tables:\n      - name: t\n";
        List<CandidateArtifactEntry> entries = List.of(
            entry("model.pm.a", new CandidateArtifact("models/_dts_import_sources/pm_ods_eqp__t.yml", sha256(tampered), tampered))
        );

        assertThatThrownBy(() -> ImportedDbtSourceDefinitions.attach(entries, PINS, Set.of()))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, failure ->
                assertThat(failure.code()).isEqualTo("MATERIALIZATION_SOURCE_CONFLICT")
            );
    }

    @Test
    void rejectsOneLogicalSourceBoundToTwoBindings() {
        List<CandidateArtifactEntry> entries = List.of(
            entry("model.pm.a", stored("pm_ods_eqp", "eqp_project_info", PROJECT_INFO)),
            entry("model.pm.b", stored("pm_ods_eqp", "eqp_project_info", NODE_PLAN))
        );

        assertThatThrownBy(() -> ImportedDbtSourceDefinitions.attach(entries, PINS, Set.of()))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, failure ->
                assertThat(failure.code()).isEqualTo("MATERIALIZATION_SOURCE_CONFLICT")
            );
    }

    private static CandidateArtifact stored(String source, String table, UUID binding) {
        var definition = new ImportedDbtSourceDefinitions.Definition(source, table, binding);
        String content = ImportedDbtSourceDefinitions.storedContent(definition);
        return new CandidateArtifact(ImportedDbtSourceDefinitions.path(definition), sha256(content), content);
    }

    private static CandidateArtifact sql(String path) {
        String content = "select 1";
        return new CandidateArtifact(path, sha256(content), content);
    }

    private static CandidateArtifactEntry entry(String uniqueId, CandidateArtifact... artifacts) {
        return new CandidateArtifactEntry(UUID.nameUUIDFromBytes(uniqueId.getBytes(StandardCharsets.UTF_8)), 1, "m", 1, "i", uniqueId, List.of(artifacts));
    }

    private static String sha256(String content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
