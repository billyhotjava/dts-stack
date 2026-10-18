package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelSpecImportRepreviewRequestParserTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final ModelSpecImportPreviewRequestParser parser = new ModelSpecImportPreviewRequestParser(mapper);

    @Test
    void acceptsOnlyAStoredRunReferenceAndFieldChoices() {
        String id = UUID.randomUUID().toString();
        String body = """
            {"repreviewRunId":"%s","fieldResolutions":[
              {"dbtUniqueId":"model.pm.fact","path":"businessName","resolution":"ACCEPT_INCOMING"}
            ]}
            """.formatted(id);
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        var parsed = parser.parse(new ByteArrayInputStream(bytes), bytes.length);
        assertThat(mapper.valueToTree(parsed).path("repreviewRunId").asText()).isEqualTo(id);
        assertThat(parsed.modelPackage()).isNull();
        assertThat(parsed.fieldResolutions()).hasSize(1);
    }

    @Test
    void rejectsAReferenceCombinedWithClientPackageOrContextOverrides() {
        for (String extra : new String[] {"\"package\":{}", "\"context\":{}", "\"semanticOverrides\":[]", "\"stagedPackageId\":\"" + UUID.randomUUID() + "\""}) {
            String body = "{\"repreviewRunId\":\"" + UUID.randomUUID() + "\"," + extra + "}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            assertThatThrownBy(() -> parser.parse(new ByteArrayInputStream(bytes), bytes.length))
                .isInstanceOf(ModelSpecImportPreviewRequestParser.RequestLimitException.class);
        }
    }

    @Test
    void stillEnforcesTheRequestByteLimitForRestoredPreviews() {
        assertThatThrownBy(() -> parser.parse(new ByteArrayInputStream(new byte[0]),
            ModelSpecImportPreviewRequestParser.MAX_REQUEST_BYTES + 1L))
            .isInstanceOf(ModelSpecImportPreviewRequestParser.RequestLimitException.class);
    }
}
