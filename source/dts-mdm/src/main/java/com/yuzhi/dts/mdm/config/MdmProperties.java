package com.yuzhi.dts.mdm.config;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "dts.mdm")
public class MdmProperties {

    private String localDeptPrefix = "DTS-";
    private int defaultChangeLimit = 500;
    private int maxChangeLimit = 2000;
    private Map<String, String> serviceTokens = new LinkedHashMap<>();

    public String getLocalDeptPrefix() {
        return localDeptPrefix;
    }

    public void setLocalDeptPrefix(String localDeptPrefix) {
        this.localDeptPrefix = localDeptPrefix;
    }

    public int getDefaultChangeLimit() {
        return defaultChangeLimit;
    }

    public void setDefaultChangeLimit(int defaultChangeLimit) {
        this.defaultChangeLimit = defaultChangeLimit;
    }

    public int getMaxChangeLimit() {
        return maxChangeLimit;
    }

    public void setMaxChangeLimit(int maxChangeLimit) {
        this.maxChangeLimit = maxChangeLimit;
    }

    public Map<String, String> getServiceTokens() {
        return serviceTokens;
    }

    public void setServiceTokens(Map<String, String> serviceTokens) {
        this.serviceTokens = serviceTokens == null ? new LinkedHashMap<>() : new LinkedHashMap<>(serviceTokens);
    }

    /** Case-insensitive lookup returning the canonical configured service name, or null if unknown. */
    public String canonicalServiceName(String declared) {
        if (declared == null || declared.isBlank()) {
            return null;
        }
        String needle = declared.trim().toLowerCase(Locale.ROOT);
        for (String key : serviceTokens.keySet()) {
            if (key != null && key.trim().toLowerCase(Locale.ROOT).equals(needle)) {
                return key.trim();
            }
        }
        return null;
    }

    public String expectedToken(String canonicalServiceName) {
        if (canonicalServiceName == null) {
            return null;
        }
        String token = serviceTokens.get(canonicalServiceName);
        if (token == null || token.isBlank()) {
            return null;
        }
        return token.trim();
    }
}
