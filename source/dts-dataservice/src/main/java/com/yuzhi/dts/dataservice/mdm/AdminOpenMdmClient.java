package com.yuzhi.dts.dataservice.mdm;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.dataservice.config.DataserviceProperties;
import com.yuzhi.dts.dataservice.config.MdmClientProperties;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Reads the internal Open-MDM v1 export over HTTP only (ADR-2 / M-4 / M-5).
 *
 * <p>By default ({@code dts.mdm.base-url} blank) this pulls from {@code dts-admin}. When
 * {@code dts.mdm.base-url} is configured, it switches seamlessly to standalone {@code dts-mdm}
 * while keeping the exact wire contract and offline-snapshot resilience.</p>
 */
@Component
public class AdminOpenMdmClient {

    static final String SERVICE_HEADER = "X-DTS-Service";
    static final String SERVICE_TOKEN_HEADER = "X-DTS-Service-Token";
    static final String EXPORT_PATH = "/api/internal/open-mdm/v1/";

    private final RestClient adminRestClient;
    private final RestClient mdmRestClient;
    private final DataserviceProperties properties;
    private final MdmClientProperties mdmProperties;
    private final ObjectMapper objectMapper;

    public AdminOpenMdmClient(RestClient adminRestClient, DataserviceProperties properties, ObjectMapper objectMapper) {
        this(adminRestClient, null, properties, new MdmClientProperties(), objectMapper);
    }

    @Autowired
    public AdminOpenMdmClient(
        @Qualifier("adminRestClient") RestClient adminRestClient,
        @Qualifier("mdmRestClient") RestClient mdmRestClient,
        DataserviceProperties properties,
        MdmClientProperties mdmProperties,
        ObjectMapper objectMapper
    ) {
        this.adminRestClient = adminRestClient;
        this.mdmRestClient = mdmRestClient;
        this.properties = properties;
        this.mdmProperties = mdmProperties == null ? new MdmClientProperties() : mdmProperties;
        this.objectMapper = objectMapper;
    }

    public String activeSource() {
        return useMdmSource() ? "dts-mdm" : "dts-admin";
    }

    public MdmExportResponse<MdmDept> fetchDepts() {
        return fetch(MdmDataset.DEPTS, MdmDept.class);
    }

    public MdmExportResponse<MdmUser> fetchUsers() {
        return fetch(MdmDataset.USERS, MdmUser.class);
    }

    private boolean useMdmSource() {
        return mdmProperties.hasBaseUrl() && mdmRestClient != null;
    }

    private <T> MdmExportResponse<T> fetch(MdmDataset dataset, Class<T> itemType) {
        DataserviceProperties.Admin admin = properties.getAdmin();
        boolean useMdm = useMdmSource();
        RestClient targetClient = useMdm ? mdmRestClient : adminRestClient;
        String serviceName = useMdm && hasText(mdmProperties.getServiceName())
            ? mdmProperties.getServiceName().trim()
            : admin.getServiceName();
        String serviceToken = useMdm && mdmProperties.hasServiceToken()
            ? mdmProperties.getServiceToken().trim()
            : admin.getServiceToken();
        if (!hasText(serviceToken)) {
            throw new SyncFailure("SERVICE_TOKEN_NOT_CONFIGURED");
        }
        String body;
        try {
            body = targetClient
                .get()
                .uri(EXPORT_PATH + dataset.exportPath())
                .accept(MediaType.APPLICATION_JSON)
                .header(SERVICE_HEADER, serviceName)
                .header(SERVICE_TOKEN_HEADER, serviceToken)
                .retrieve()
                .body(String.class);
        } catch (RestClientResponseException ex) {
            throw new SyncFailure("HTTP_" + ex.getStatusCode().value());
        } catch (RestClientException ex) {
            throw new SyncFailure("TRANSPORT_" + rootCauseName(ex));
        }
        if (body == null || body.isBlank()) {
            throw new SyncFailure("EMPTY_BODY");
        }
        JavaType type = objectMapper.getTypeFactory().constructParametricType(MdmExportResponse.class, itemType);
        try {
            return objectMapper.readValue(body, type);
        } catch (IOException ex) {
            throw new SyncFailure("INVALID_JSON");
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String rootCauseName(Throwable ex) {
        Throwable cursor = ex;
        while (cursor.getCause() != null && cursor.getCause() != cursor) {
            cursor = cursor.getCause();
        }
        return cursor.getClass().getSimpleName();
    }

    /** A sync attempt failed; the code is safe to store in {@code ds_snapshot_state.last_error}. */
    public static final class SyncFailure extends RuntimeException {

        private final String code;

        public SyncFailure(String code) {
            super(code, null, false, false);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
