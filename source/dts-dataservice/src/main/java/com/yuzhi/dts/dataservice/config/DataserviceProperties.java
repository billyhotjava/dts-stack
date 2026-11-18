package com.yuzhi.dts.dataservice.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "dts.dataservice")
public class DataserviceProperties {

    private final Admin admin = new Admin();
    private final Platform platform = new Platform();
    private final Mdm mdm = new Mdm();
    private final OpenApi openapi = new OpenApi();
    private final Audit audit = new Audit();

    public Admin getAdmin() {
        return admin;
    }

    public Platform getPlatform() {
        return platform;
    }

    public Mdm getMdm() {
        return mdm;
    }

    public OpenApi getOpenapi() {
        return openapi;
    }

    public Audit getAudit() {
        return audit;
    }

    public static class Admin {

        private String baseUrl = "http://dts-admin:8081";
        private String serviceName = "dts-dataservice";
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

        public boolean hasServiceToken() {
            return serviceToken != null && !serviceToken.isBlank();
        }
    }

    /** Sprint110 F6: data API queries run in dts-platform; credential shared with platform trusted-services.dts-dataservice. */
    public static class Platform {

        private String baseUrl = "http://dts-platform:8081";
        private String serviceToken = "";
        private Duration connectTimeout = Duration.ofSeconds(5);
        private Duration readTimeout = Duration.ofSeconds(60);

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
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

        public boolean hasServiceToken() {
            return serviceToken != null && !serviceToken.isBlank();
        }
    }

    public static class Mdm {

        private boolean syncEnabled = true;
        private Duration syncInterval = Duration.ofMinutes(5);
        private Duration initialDelay = Duration.ofSeconds(15);
        private double minRetainRatio = 0.5d;
        private Duration staleWarnAfter = Duration.ofHours(1);

        public boolean isSyncEnabled() {
            return syncEnabled;
        }

        public void setSyncEnabled(boolean syncEnabled) {
            this.syncEnabled = syncEnabled;
        }

        public Duration getSyncInterval() {
            return syncInterval;
        }

        public void setSyncInterval(Duration syncInterval) {
            this.syncInterval = syncInterval;
        }

        public Duration getInitialDelay() {
            return initialDelay;
        }

        public void setInitialDelay(Duration initialDelay) {
            this.initialDelay = initialDelay;
        }

        public double getMinRetainRatio() {
            return minRetainRatio;
        }

        public void setMinRetainRatio(double minRetainRatio) {
            this.minRetainRatio = minRetainRatio;
        }

        public Duration getStaleWarnAfter() {
            return staleWarnAfter;
        }

        public void setStaleWarnAfter(Duration staleWarnAfter) {
            this.staleWarnAfter = staleWarnAfter;
        }
    }

    public static class OpenApi {

        private Duration tokenCacheTtl = Duration.ofSeconds(60);
        private Duration counterFlushInterval = Duration.ofSeconds(10);

        public Duration getTokenCacheTtl() {
            return tokenCacheTtl;
        }

        public void setTokenCacheTtl(Duration tokenCacheTtl) {
            this.tokenCacheTtl = tokenCacheTtl;
        }

        public Duration getCounterFlushInterval() {
            return counterFlushInterval;
        }

        public void setCounterFlushInterval(Duration counterFlushInterval) {
            this.counterFlushInterval = counterFlushInterval;
        }
    }

    public static class Audit {

        private boolean enabled = true;
        private int batchSize = 100;
        private Duration pollInterval = Duration.ofSeconds(5);
        private Duration maxBackoff = Duration.ofMinutes(5);
        private long backlogWarn = 100_000L;
        private Duration retainSent = Duration.ofDays(7);

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }

        public Duration getPollInterval() {
            return pollInterval;
        }

        public void setPollInterval(Duration pollInterval) {
            this.pollInterval = pollInterval;
        }

        public Duration getMaxBackoff() {
            return maxBackoff;
        }

        public void setMaxBackoff(Duration maxBackoff) {
            this.maxBackoff = maxBackoff;
        }

        public long getBacklogWarn() {
            return backlogWarn;
        }

        public void setBacklogWarn(long backlogWarn) {
            this.backlogWarn = backlogWarn;
        }

        public Duration getRetainSent() {
            return retainSent;
        }

        public void setRetainSent(Duration retainSent) {
            this.retainSent = retainSent;
        }
    }
}
