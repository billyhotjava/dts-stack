package com.yuzhi.dts.dataservice.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Optional V225-F6 State-Pull switchover properties ({@code dts.mdm.*}).
 *
 * <p>When {@code base-url} is blank (the default), {@code AdminOpenMdmClient} continues pulling
 * {@code /api/internal/open-mdm/v1/depts|users} from {@code dts-admin} with zero behavior change.
 * When {@code base-url} is configured, pulls switch seamlessly to standalone {@code dts-mdm};
 * {@code service-token} falls back to {@code dts.dataservice.admin.service-token} when omitted.</p>
 */
@ConfigurationProperties(prefix = "dts.mdm")
public class MdmClientProperties {

    private String baseUrl = "";
    private String serviceName = "";
    private String serviceToken = "";
    private Duration connectTimeout = Duration.ofSeconds(5);
    private Duration readTimeout = Duration.ofSeconds(30);

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getServiceName() {
        return serviceName;
    }

    public void setServiceName(String serviceName) {
        this.serviceName = serviceName;
    }

    public String getServiceToken() {
        return serviceToken;
    }

    public void setServiceToken(String serviceToken) {
        this.serviceToken = serviceToken;
    }

    public Duration getConnectTimeout() {
        return connectTimeout;
    }

    public void setConnectTimeout(Duration connectTimeout) {
        this.connectTimeout = connectTimeout;
    }

    public Duration getReadTimeout() {
        return readTimeout;
    }

    public void setReadTimeout(Duration readTimeout) {
        this.readTimeout = readTimeout;
    }

    public boolean hasBaseUrl() {
        return baseUrl != null && !baseUrl.isBlank();
    }

    public boolean hasServiceToken() {
        return serviceToken != null && !serviceToken.isBlank();
    }

    public String normalizedBaseUrl() {
        return baseUrl == null ? "" : baseUrl.trim().replaceAll("/+$", "");
    }
}
