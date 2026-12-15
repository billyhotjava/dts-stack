package com.yuzhi.dts.platform.domain.compute;

import com.yuzhi.dts.platform.domain.AbstractAuditingEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.util.UUID;

@Entity
@Table(name = "infra_notebook_hub_config")
public class InfraNotebookHubConfig extends AbstractAuditingEntity<UUID> implements Serializable {

    private static final long serialVersionUID = 1L;

    @Id
    @GeneratedValue
    @Column(name = "id", columnDefinition = "uuid")
    private UUID id;

    @Column(name = "config_key", nullable = false, unique = true, length = 64)
    private String configKey = "default";

    @Column(name = "enabled", nullable = false)
    private Boolean enabled = Boolean.TRUE;

    @Column(name = "hub_internal_url", length = 255)
    private String hubInternalUrl;

    @Column(name = "hub_public_base_path", length = 128)
    private String hubPublicBasePath = "/jupyter";

    @Column(name = "api_token_enc", columnDefinition = "text")
    private String apiTokenEnc;

    @Column(name = "port_range_start", nullable = false)
    private Integer portRangeStart = 30000;

    @Column(name = "port_range_end", nullable = false)
    private Integer portRangeEnd = 30999;

    @Column(name = "default_idle_timeout_minutes", nullable = false)
    private Integer defaultIdleTimeoutMinutes = 120;

    @Column(name = "dcu_idle_timeout_minutes", nullable = false)
    private Integer dcuIdleTimeoutMinutes = 60;

    @Column(name = "probe_interval_seconds", nullable = false)
    private Integer probeIntervalSeconds = 30;

    @Column(name = "probe_failure_threshold", nullable = false)
    private Integer probeFailureThreshold = 3;

    @Column(name = "allow_cross_domain_scheduling", nullable = false)
    private Boolean allowCrossDomainScheduling = Boolean.TRUE;

    @Override
    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public String getConfigKey() {
        return configKey;
    }

    public void setConfigKey(String configKey) {
        this.configKey = configKey;
    }

    public Boolean getEnabled() {
        return enabled;
    }

    public void setEnabled(Boolean enabled) {
        this.enabled = enabled;
    }

    public String getHubInternalUrl() {
        return hubInternalUrl;
    }

    public void setHubInternalUrl(String hubInternalUrl) {
        this.hubInternalUrl = hubInternalUrl;
    }

    public String getHubPublicBasePath() {
        return hubPublicBasePath;
    }

    public void setHubPublicBasePath(String hubPublicBasePath) {
        this.hubPublicBasePath = hubPublicBasePath;
    }

    public String getApiTokenEnc() {
        return apiTokenEnc;
    }

    public void setApiTokenEnc(String apiTokenEnc) {
        this.apiTokenEnc = apiTokenEnc;
    }

    public Integer getPortRangeStart() {
        return portRangeStart;
    }

    public void setPortRangeStart(Integer portRangeStart) {
        this.portRangeStart = portRangeStart;
    }

    public Integer getPortRangeEnd() {
        return portRangeEnd;
    }

    public void setPortRangeEnd(Integer portRangeEnd) {
        this.portRangeEnd = portRangeEnd;
    }

    public Integer getDefaultIdleTimeoutMinutes() {
        return defaultIdleTimeoutMinutes;
    }

    public void setDefaultIdleTimeoutMinutes(Integer defaultIdleTimeoutMinutes) {
        this.defaultIdleTimeoutMinutes = defaultIdleTimeoutMinutes;
    }

    public Integer getDcuIdleTimeoutMinutes() {
        return dcuIdleTimeoutMinutes;
    }

    public void setDcuIdleTimeoutMinutes(Integer dcuIdleTimeoutMinutes) {
        this.dcuIdleTimeoutMinutes = dcuIdleTimeoutMinutes;
    }

    public Integer getProbeIntervalSeconds() {
        return probeIntervalSeconds;
    }

    public void setProbeIntervalSeconds(Integer probeIntervalSeconds) {
        this.probeIntervalSeconds = probeIntervalSeconds;
    }

    public Integer getProbeFailureThreshold() {
        return probeFailureThreshold;
    }

    public void setProbeFailureThreshold(Integer probeFailureThreshold) {
        this.probeFailureThreshold = probeFailureThreshold;
    }

    public Boolean getAllowCrossDomainScheduling() {
        return allowCrossDomainScheduling;
    }

    public void setAllowCrossDomainScheduling(Boolean allowCrossDomainScheduling) {
        this.allowCrossDomainScheduling = allowCrossDomainScheduling;
    }
}
