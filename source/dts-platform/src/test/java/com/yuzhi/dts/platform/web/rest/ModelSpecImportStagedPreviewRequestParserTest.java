package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.PreviewRequest;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** S106 F4-T01: previews that reference a server-staged package may cover a whole large package. */
class ModelSpecImportStagedPreviewRequestParserTest {

    private static final int LARGE = 2_000;

    private final ModelSpecImportPreviewRequestParser parser = new ModelSpecImportPreviewRequestParser(new ObjectMapper());

    @Test
    void acceptsAStagedReferenceSelectingAndOverridingTwoThousandModels() {
        UUID stagedPackageId = UUID.randomUUID();
        String json = stagedRequest(stagedPackageId, LARGE, LARGE, 600);

        var parsed = parse(json);

        assertThat(parsed.stagedPackageId()).isEqualTo(stagedPackageId);
        assertThat(parsed.modelPackage()).isNull();
        assertThat(parsed.selectedUniqueIds()).hasSize(LARGE);
        assertThat(parsed.semanticOverrides()).hasSize(LARGE);
        assertThat(parsed.context().sourceMappings()).hasSize(600);
    }

    @Test
    void inlinePackageRequestsKeepTheirHistoricalSelectionLimit() {
        String ids = ids(ModelSpecImportPreviewRequestParser.MAX_SELECTED_UNIQUE_IDS + 1);
        String json = "{\"package\":{},\"inspectionProof\":\"p\",\"context\":{\"planId\":\"" + UUID.randomUUID() + "\"},\"selectedUniqueIds\":[" + ids + "]}";

        assertInvalid(json);
    }

    @Test
    void rejectsAStagedReferenceThatAlsoCarriesAPackage() {
        String json =
            "{\"stagedPackageId\":\"" + UUID.randomUUID() + "\",\"package\":{},\"inspectionProof\":\"p\",\"context\":{\"planId\":\"" + UUID.randomUUID() + "\"}}";

        assertInvalid(json);
    }

    @Test
    void rejectsMalformedStagedIdsAndOversizedStagedSelections() {
        assertInvalid("{\"stagedPackageId\":\"not-a-uuid\",\"inspectionProof\":\"p\",\"context\":{\"planId\":\"" + UUID.randomUUID() + "\"}}");
        assertInvalid("{\"stagedPackageId\":42,\"inspectionProof\":\"p\",\"context\":{\"planId\":\"" + UUID.randomUUID() + "\"}}");
        assertInvalid(stagedRequest(UUID.randomUUID(), ModelSpecImportPreviewRequestParser.MAX_STAGED_SELECTED_UNIQUE_IDS + 1, 0, 0));
    }

    @Test
    void stagedReferencesStillBoundNonSelectionArrays() {
        String renames = IntStream
            .range(0, ModelSpecImportPreviewRequestParser.MAX_NESTED_COLLECTION + 1)
            .mapToObj(index -> "{\"oldUniqueId\":\"model.p.o" + index + "\",\"newUniqueId\":\"model.p.n" + index + "\"}")
            .collect(Collectors.joining(","));
        String json =
            "{\"stagedPackageId\":\"" + UUID.randomUUID() + "\",\"inspectionProof\":\"p\",\"context\":{\"planId\":\"" + UUID.randomUUID() +
            "\"},\"renameMappings\":[" + renames + "]}";

        assertInvalid(json);
    }

    @Test
    void applyAcceptsAWholeStagedSelectionInOneAttempt() {
        String json =
            "{\"runId\":\"" + UUID.randomUUID() + "\",\"previewHash\":\"" + "a".repeat(64) +
            "\",\"idempotencyKey\":\"k-1\",\"selectedUniqueIds\":[" + ids(LARGE) + "],\"conflictResolutions\":{}}";
        byte[] body = json.getBytes(StandardCharsets.UTF_8);

        var parsed = parser.parseApply(new ByteArrayInputStream(body), body.length);

        assertThat(parsed.selectedUniqueIds()).hasSize(LARGE);
        assertThatThrownBy(() -> {
            String tooMany =
                "{\"runId\":\"" + UUID.randomUUID() + "\",\"previewHash\":\"" + "a".repeat(64) +
                "\",\"idempotencyKey\":\"k-1\",\"selectedUniqueIds\":[" + ids(ModelSpecImportPreviewRequestParser.MAX_APPLY_SELECTED_UNIQUE_IDS + 1) + "]}";
            byte[] tooManyBody = tooMany.getBytes(StandardCharsets.UTF_8);
            parser.parseApply(new ByteArrayInputStream(tooManyBody), tooManyBody.length);
        })
            .isInstanceOf(ModelSpecImportPreviewRequestParser.RequestLimitException.class);
    }

    private static String stagedRequest(UUID stagedPackageId, int selected, int overrides, int sources) {
        String overrideJson = IntStream
            .range(0, overrides)
            .mapToObj(index -> "{\"modelUniqueId\":\"model.p.m" + index + "\",\"businessName\":\"模型" + index + "\",\"layer\":\"DWD\"}")
            .collect(Collectors.joining(","));
        String sourceJson = IntStream
            .range(0, sources)
            .mapToObj(index -> "\"source.p.s" + index + "\":\"" + UUID.randomUUID() + "\"")
            .collect(Collectors.joining(","));
        return (
            "{\"stagedPackageId\":\"" + stagedPackageId + "\",\"inspectionProof\":\"proof-v1\"," +
            "\"context\":{\"planId\":\"" + UUID.randomUUID() + "\",\"domainMappings\":{},\"sourceMappings\":{" + sourceJson + "}}," +
            "\"selectedUniqueIds\":[" + ids(selected) + "],\"semanticOverrides\":[" + overrideJson + "],\"renameMappings\":[]}"
        );
    }

    private static String ids(int count) {
        return IntStream.range(0, count).mapToObj(index -> "\"model.p.m" + index + "\"").collect(Collectors.joining(","));
    }

    private PreviewRequest parse(String json) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        return parser.parse(new ByteArrayInputStream(body), body.length);
    }

    private void assertInvalid(String json) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> parser.parse(new ByteArrayInputStream(body), body.length))
            .isInstanceOf(ModelSpecImportPreviewRequestParser.RequestLimitException.class)
            .satisfies(error ->
                assertThat(((ModelSpecImportPreviewRequestParser.RequestLimitException) error).code()).isEqualTo("MODEL_IMPORT_REQUEST_INVALID")
            );
    }
}
