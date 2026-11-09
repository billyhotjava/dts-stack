package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationChecksumCodec;
import com.yuzhi.dts.platform.service.modeling.ModelPackageCanonicalProjector;
import com.yuzhi.dts.platform.service.modeling.ModelSpecSnapshotCodec;
import com.yuzhi.dts.platform.service.modeling.imports.ModelPackageFixtures;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.Column;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageModel;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ModelPackageTemporalTypesTest {

    @ParameterizedTest
    @CsvSource({
        "timestamp with time zone, timestamptz",
        "timestamptz, timestamptz",
        "timestamp without time zone, timestamp",
        "timestamp, timestamp"
    })
    void preservesTimestampTimezoneWhenProjectingAnImportedModel(String databaseType, String modelType) {
        ObjectMapper json = new ObjectMapper();
        var projector = new ModelPackageCanonicalProjector(
            json, new ModelSpecSnapshotCodec(json), new ModelImplementationChecksumCodec(json)
        );
        PackageModel base = ModelPackageFixtures.validPackage().models().getFirst();
        PackageModel model = new PackageModel(
            base.dbtUniqueId(), base.name(), base.description(), base.resourcePath(), base.sql(),
            base.materialization(), base.config(), base.tags(),
            List.of(new Column("budget_id", "时间标识", databaseType, "KEY", List.of("not_null"))),
            base.tests(), base.dependencies(), base.semantics(), base.conversion()
        );
        var projection = projector.project(new ModelPackageCanonicalProjector.ProjectRequest(
            UUID.fromString("10000000-0000-0000-0000-000000000070"),
            UUID.fromString("20000000-0000-0000-0000-000000000070"),
            "pjm", model, true,
            List.of(new ModelPackageCanonicalProjector.SourceTarget(
                UUID.fromString("30000000-0000-0000-0000-000000000070"),
                "TABLE", "source.pjm.budget", "ODS", "source-v1"
            )), List.of(), null
        ));

        assertThat(projection.issues()).noneMatch(issue -> "MODEL_SPEC_FIELD_INVALID".equals(issue.code()));
        assertThat(projection.modelSpecCommand().fields().getFirst().dataType()).isEqualTo(modelType);
        assertThat(projection.modelSpecChecksum()).isNotBlank();
    }
}
