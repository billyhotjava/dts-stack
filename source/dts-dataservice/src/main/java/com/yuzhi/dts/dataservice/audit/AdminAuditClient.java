package com.yuzhi.dts.dataservice.audit;

import com.yuzhi.dts.dataservice.config.DataserviceProperties;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * POSTs one outbox event to dts-admin {@code /api/audit-events} and classifies the answer, following
 * the analytics producer (S10DC-178): delivered / retry later / needs operator attention.
 */
@Component
public class AdminAuditClient {

    static final String AUDIT_PATH = "/api/audit-events";

    private final RestClient restClient;
    private final DataserviceProperties properties;

    public AdminAuditClient(RestClient adminRestClient, DataserviceProperties properties) {
        this.restClient = adminRestClient;
        this.properties = properties;
    }

    public Result submit(String payloadJson) {
        DataserviceProperties.Admin admin = properties.getAdmin();
        if (!admin.hasServiceToken()) {
            return Result.retry("SERVICE_TOKEN_NOT_CONFIGURED");
        }
        try {
            ResponseEntity<Map> response = restClient
                .post()
                .uri(AUDIT_PATH)
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-DTS-Service", admin.getServiceName())
                .header("X-DTS-Service-Token", admin.getServiceToken())
                .body(payloadJson)
                .retrieve()
                .toEntity(Map.class);
            return response.getStatusCode().is2xxSuccessful() ? Result.delivered() : Result.retry("HTTP_" + response.getStatusCode().value());
        } catch (RestClientResponseException ex) {
            int code = ex.getStatusCode().value();
            if (code == 400 || code == 409 || code == 413 || code == 415 || code == 422) {
                return Result.rejected("HTTP_" + code);
            }
            return Result.retry("HTTP_" + code);
        } catch (RestClientException ex) {
            return Result.retry("TRANSPORT_" + ex.getClass().getSimpleName());
        }
    }

    public enum Outcome {
        DELIVERED,
        RETRY,
        REJECTED,
    }

    public record Result(Outcome outcome, String error) {
        static Result delivered() {
            return new Result(Outcome.DELIVERED, null);
        }

        static Result retry(String error) {
            return new Result(Outcome.RETRY, error);
        }

        static Result rejected(String error) {
            return new Result(Outcome.REJECTED, error);
        }
    }
}
