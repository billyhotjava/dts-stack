package com.yuzhi.dts.platform.config;

import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Binds {@code dts.modeling.import.limits.*}; keys and hard caps are defined by {@link ModelImportLimits.Limit}. */
@Configuration
@ConfigurationProperties(prefix = "dts.modeling.import")
public class ModelImportLimitsProperties {

    private Map<String, Long> limits = new LinkedHashMap<>();

    public Map<String, Long> getLimits() {
        return limits;
    }

    public void setLimits(Map<String, Long> limits) {
        this.limits = limits == null ? new LinkedHashMap<>() : limits;
    }

    @Bean
    public ModelImportLimits modelImportLimits() {
        return ModelImportLimits.fromConfigured(limits);
    }
}
