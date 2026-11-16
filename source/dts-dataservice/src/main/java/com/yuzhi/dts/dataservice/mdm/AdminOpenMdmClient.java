package com.yuzhi.dts.dataservice.mdm;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.dataservice.config.DataserviceProperties;
import java.io.IOException;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Reads the dts-admin internal export over HTTP only (ADR-2). No dts-admin class is referenced;
 * the DTOs in this package are the consumer side of the shared contract fixtures (F4/T03).
 */
@Component
public class AdminOpenMdmClient {

    static final String SERVICE_HEADER = "X-DTS-Service";
    static final String SERVICE_TOKEN_HEADER = "X-DTS-Service-Token";
    static final String EXPORT_PATH = "/api/internal/open-mdm/v1/";

    private final RestClient restClient;
    private final DataserviceProperties properties;
    private final ObjectMapper objectMapper;

    public AdminOpenMdmClient(RestClient adminRestClient, DataserviceProperties properties, ObjectMapper objectMapper) {
        this.restClient = adminRestClient;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public MdmExportResponse<MdmDept> fetchDepts() {
        return fetch(MdmDataset.DEPTS, MdmDept.class);
    }

    public MdmExportResponse<MdmUser> fetchUsers() {
        return fetch(MdmDataset.USERS, MdmUser.class);
    }

    private <T> MdmExportResponse<T> fetch(MdmDataset dataset, Class<T> itemType) {
        DataserviceProperties.Admin admin = properties.getAdmin();
        if (!admin.hasServiceToken()) {
            throw new SyncFailure("SERVICE_TOKEN_NOT_CONFIGURED");
        }
        String body;
        try {
            body = restClient
                .get()
                .uri(EXPORT_PATH + dataset.exportPath())
                .accept(MediaType.APPLICATION_JSON)
                .header(SERVICE_HEADER, admin.getServiceName())
                .header(SERVICE_TOKEN_HEADER, admin.getServiceToken())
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
