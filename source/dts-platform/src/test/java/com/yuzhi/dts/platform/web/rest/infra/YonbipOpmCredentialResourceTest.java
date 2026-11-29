package com.yuzhi.dts.platform.web.rest.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.infra.YonbipOpmCredentialService;
import com.yuzhi.dts.platform.service.infra.dto.YonbipOpmCredentialRequest;
import com.yuzhi.dts.platform.service.infra.dto.YonbipOpmCredentialResult;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class YonbipOpmCredentialResourceTest {

    private static String singleLinePublicKey;

    @Mock
    private AuditService auditService;

    private YonbipOpmCredentialResource resource;

    @BeforeAll
    static void generateKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        singleLinePublicKey = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
    }

    @BeforeEach
    void setUp() {
        resource = new YonbipOpmCredentialResource(new YonbipOpmCredentialService(), auditService);
    }

    @Test
    void generateCredentialsSetsNoStoreHeadersAndAuditsWithoutSecrets() {
        YonbipOpmCredentialRequest request = new YonbipOpmCredentialRequest(
            "SIM_BC01",
            "SIM_DTS_APP",
            "plain-secret-must-not-be-audited",
            singleLinePublicKey,
            "{}"
        );

        ResponseEntity<ApiResponse<YonbipOpmCredentialResult>> response = resource.generateCredentials(request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
        assertThat(response.getHeaders().getFirst(HttpHeaders.PRAGMA)).isEqualTo("no-cache");
        assertThat(response.getBody()).isNotNull();
        YonbipOpmCredentialResult data = response.getBody().getData();
        assertThat(data).isNotNull();
        assertThat(data.loginUrl()).contains("client_secret={{secrets.password}}");
        assertThat(data.defaultHeaders()).containsEntry("client_id", "SIM_DTS_APP");

        verify(auditService).auditAction(
            eq("FOUNDATION_DATASOURCE_REGISTER"),
            eq(AuditStage.SUCCESS),
            eq("yonbip-opm-credential"),
            argThat(payload -> {
                if (!(payload instanceof Map<?, ?> map)) {
                    return false;
                }
                String serialized = map.toString();
                return (
                    "SIM_BC01".equals(map.get("bizCenter")) &&
                    "SIM_DTS_APP".equals(map.get("clientId")) &&
                    Boolean.FALSE.equals(map.get("customBody")) &&
                    !serialized.contains("plain-secret-must-not-be-audited") &&
                    !serialized.contains(singleLinePublicKey) &&
                    map.keySet().stream().noneMatch(k ->
                        List.of("clientSecret", "publicKey", "encryptedClientSecret", "signature", "loginUrl").contains(
                            String.valueOf(k)
                        )
                    )
                );
            })
        );
    }

    @Test
    void generateCredentialsTranslatesValidationErrorsToBadRequestAndAuditsFailure() {
        YonbipOpmCredentialRequest invalid = new YonbipOpmCredentialRequest(
            "SIM_BC01",
            "SIM_DTS_APP",
            "plain-secret",
            "-----BEGIN PUBLIC KEY-----\n" + singleLinePublicKey + "\n-----END PUBLIC KEY-----",
            "{}"
        );

        assertThatThrownBy(() -> resource.generateCredentials(invalid))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> {
                ResponseStatusException rse = (ResponseStatusException) ex;
                assertThat(rse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                assertThat(rse.getReason()).contains("PEM");
            });

        verify(auditService).auditAction(
            eq("FOUNDATION_DATASOURCE_REGISTER"),
            eq(AuditStage.FAIL),
            eq("yonbip-opm-credential"),
            argThat(payload ->
                payload instanceof Map<?, ?> map &&
                "IllegalArgumentException".equals(map.get("errorType")) &&
                !map.toString().contains("plain-secret")
            )
        );
    }
}
