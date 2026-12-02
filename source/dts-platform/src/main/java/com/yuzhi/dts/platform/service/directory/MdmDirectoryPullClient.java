package com.yuzhi.dts.platform.service.directory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

/**
 * F6/S4/T02: Opt-in State-Pull directory client in dts-platform that reads canonical department
 * snapshots from standalone {@code dts-mdm} ({@code /api/internal/open-mdm/v1/depts}) when
 * {@code dts.mdm.base-url} is configured, falling back seamlessly to {@link AdminDirectoryGateway}
 * when blank or unavailable.
 */
@Component
public class MdmDirectoryPullClient {

    private static final Logger LOG = LoggerFactory.getLogger(MdmDirectoryPullClient.class);

    private final AdminDirectoryGateway fallbackGateway;
    private final ObjectMapper objectMapper;
    private final RestTemplate restTemplate;
    private final String mdmBaseUrl;
    private final String mdmServiceToken;

    @Autowired
    public MdmDirectoryPullClient(
        AdminDirectoryGateway fallbackGateway,
        ObjectMapper objectMapper,
        @Value("${dts.mdm.base-url:}") String mdmBaseUrl,
        @Value("${dts.mdm.service-token:}") String mdmServiceToken
    ) {
        this(fallbackGateway, objectMapper, new RestTemplate(), mdmBaseUrl, mdmServiceToken);
    }

    MdmDirectoryPullClient(
        AdminDirectoryGateway fallbackGateway,
        ObjectMapper objectMapper,
        RestTemplate restTemplate,
        String mdmBaseUrl,
        String mdmServiceToken
    ) {
        this.fallbackGateway = fallbackGateway;
        this.objectMapper = objectMapper;
        this.restTemplate = restTemplate;
        this.mdmBaseUrl = mdmBaseUrl == null ? "" : mdmBaseUrl.trim();
        this.mdmServiceToken = mdmServiceToken == null ? "" : mdmServiceToken.trim();
    }

    public boolean isStandaloneMdmEnabled() {
        return StringUtils.hasText(mdmBaseUrl);
    }

    public List<AdminDirectoryGateway.ModelingDepartment> fetchCanonicalDepartments() {
        if (!isStandaloneMdmEnabled()) {
            return fallbackGateway.modelingDepartments();
        }
        String url = (mdmBaseUrl.endsWith("/") ? mdmBaseUrl.substring(0, mdmBaseUrl.length() - 1) : mdmBaseUrl)
            + "/api/internal/open-mdm/v1/depts";
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-DTS-Service", "dts-platform");
        if (StringUtils.hasText(mdmServiceToken)) {
            headers.set("X-DTS-Service-Token", mdmServiceToken);
        }
        try {
            ResponseEntity<String> response = restTemplate.exchange(url, HttpMethod.GET, new HttpEntity<>(headers), String.class);
            if (!response.getStatusCode().is2xxSuccessful() || !StringUtils.hasText(response.getBody())) {
                return fallbackGateway.modelingDepartments();
            }
            JsonNode root = objectMapper.readTree(response.getBody());
            JsonNode items = root.has("items") && root.get("items").isArray()
                ? root.get("items")
                : root.path("data").path("items");
            if (!items.isArray()) {
                return fallbackGateway.modelingDepartments();
            }
            List<AdminDirectoryGateway.ModelingDepartment> result = new ArrayList<>();
            for (JsonNode item : items) {
                int status = item.path("status").asInt(1);
                String code = item.path("deptCode").asText("");
                String name = item.path("deptName").asText(code);
                if (status == 1 && StringUtils.hasText(code)) {
                    result.add(new AdminDirectoryGateway.ModelingDepartment(code.trim(), name.trim()));
                }
            }
            return result;
        } catch (Exception ex) {
            LOG.warn("dts-mdm department pull unavailable, falling back to dts-admin gateway: {}", ex.getMessage());
            return fallbackGateway.modelingDepartments();
        }
    }
}
