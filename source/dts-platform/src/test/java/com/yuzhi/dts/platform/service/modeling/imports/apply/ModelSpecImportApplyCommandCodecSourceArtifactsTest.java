package com.yuzhi.dts.platform.service.modeling.imports.apply;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelingDbtArtifactImportService.ArtifactType;
import com.yuzhi.dts.platform.service.modeling.ModelingDbtArtifactImportService.NodeKind;
import org.junit.jupiter.api.Test;

class ModelSpecImportApplyCommandCodecSourceArtifactsTest {

    @Test
    void storesOnlyLogicalIdentityAndBindingForEachResolvedSource() throws Exception {
        var dependency = new ObjectMapper().readTree(
            """
            {"technicalPathNodes":["model.pm.stg_eqp__project_info"],
             "sourceNodeBindings":{
               "source.pm_analytics_v3.pm_ods_eqp.eqp_project_info":"8dbe1c5b-e111-4b40-81d6-7d78924d4d04",
               "source.pm_analytics_v3.pm_ods_eqp.not-an-identifier":"8dbe1c5b-e111-4b40-81d6-7d78924d4d05",
               "source.pm_analytics_v3.pm_ods_eqp.eqp_node_plan":"not-a-uuid"}}
            """
        );

        var artifacts = ModelSpecImportApplyCommandCodec.importedSourceArtifacts(dependency);

        assertThat(artifacts).singleElement().satisfies(artifact -> {
            assertThat(artifact.dbtUniqueId()).isEqualTo("source.pm_analytics_v3.pm_ods_eqp.eqp_project_info");
            assertThat(artifact.nodeKind()).isEqualTo(NodeKind.SOURCE);
            assertThat(artifact.artifactType()).isEqualTo(ArtifactType.SCHEMA);
            assertThat(artifact.path()).isEqualTo("models/_dts_import_sources/pm_ods_eqp__eqp_project_info.yml");
            assertThat(artifact.content())
                .contains("- name: pm_ods_eqp", "- name: eqp_project_info", "dts_source_binding_id: 8dbe1c5b-e111-4b40-81d6-7d78924d4d04")
                .doesNotContain("schema:", "identifier:");
        });
    }

    @Test
    void legacyPinsWithoutSourceBindingsProduceNoSourceArtifacts() throws Exception {
        var dependency = new ObjectMapper().readTree("{\"canonicalDependencies\":[],\"technicalPathNodes\":[]}");

        assertThat(ModelSpecImportApplyCommandCodec.importedSourceArtifacts(dependency)).isEmpty();
    }
}
