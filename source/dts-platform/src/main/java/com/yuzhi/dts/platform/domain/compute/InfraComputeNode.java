package com.yuzhi.dts.platform.domain.compute;

import com.yuzhi.dts.platform.domain.AbstractAuditingEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "infra_compute_node")
public class InfraComputeNode extends AbstractAuditingEntity<UUID> implements Serializable {

    private static final long serialVersionUID = 1L;

    @Id
    @GeneratedValue
    @Column(name = "id", columnDefinition = "uuid")
    private UUID id;

    @Column(name = "node_code", nullable = false, unique = true, length = 64)
    private String nodeCode;

    @Column(name = "display_name", nullable = false, length = 128)
    private String displayName;

    @Column(name = "node_role", nullable = false, length = 32)
    private String nodeRole = "DCU_TRAINING";

    @Column(name = "data_domain", nullable = false, length = 32)
    private String dataDomain = "SHARED";

    @Column(name = "arch", nullable = false, length = 32)
    private String arch = "x86_64";

    @Column(name = "mgmt_ip", length = 64)
    private String mgmtIp;

    @Column(name = "data_ip_100g", length = 64)
    private String dataIp100g;

    @Column(name = "bmc_address", length = 128)
    private String bmcAddress;

    @Column(name = "cpu_model", length = 128)
    private String cpuModel;

    @Column(name = "cpu_sockets")
    private Integer cpuSockets;

    @Column(name = "cpu_cores_total")
    private Integer cpuCoresTotal;

    @Column(name = "memory_total_gb")
    private Integer memoryTotalGb;

    @Column(name = "expected_dcu_count")
    private Integer expectedDcuCount = 0;

    @Column(name = "expected_dcu_model", length = 128)
    private String expectedDcuModel;

    @Column(name = "local_storage_desc", length = 512)
    private String localStorageDesc;

    @Column(name = "network_desc", length = 512)
    private String networkDesc;

    @Column(name = "os_version", length = 128)
    private String osVersion;

    @Column(name = "driver_version", length = 128)
    private String driverVersion;

    @Column(name = "dtk_version", length = 128)
    private String dtkVersion;

    @Column(name = "docker_version", length = 128)
    private String dockerVersion;

    @Column(name = "shared_mount_path", length = 255)
    private String sharedMountPath;

    @Column(name = "docker_endpoint", length = 255)
    private String dockerEndpoint;

    @Column(name = "dcu_exporter_url", length = 255)
    private String dcuExporterUrl;

    @Column(name = "tls_credentials_enc", columnDefinition = "text")
    private String tlsCredentialsEnc;

    @Column(name = "agent_url", length = 255)
    private String agentUrl;

    @Column(name = "agent_token_enc", columnDefinition = "text")
    private String agentTokenEnc;

    @Column(name = "admin_status", nullable = false, length = 32)
    private String adminStatus = "ACTIVE";

    @Column(name = "health_status", nullable = false, length = 32)
    private String healthStatus = "UNKNOWN";

    @Column(name = "consecutive_probe_failures", nullable = false)
    private Integer consecutiveProbeFailures = 0;

    @Column(name = "last_probe_at")
    private Instant lastProbeAt;

    @Column(name = "last_probe_ok_at")
    private Instant lastProbeOkAt;

    @Column(name = "last_probe_error", length = 1024)
    private String lastProbeError;

    @Version
    @Column(name = "lock_version", nullable = false)
    private Long lockVersion = 0L;

    @Column(name = "remark", length = 1024)
    private String remark;

    @Override
    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public String getNodeCode() {
        return nodeCode;
    }

    public void setNodeCode(String nodeCode) {
        this.nodeCode = nodeCode;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public String getNodeRole() {
        return nodeRole;
    }

    public void setNodeRole(String nodeRole) {
        this.nodeRole = nodeRole;
    }

    public String getDataDomain() {
        return dataDomain;
    }

    public void setDataDomain(String dataDomain) {
        this.dataDomain = dataDomain;
    }

    public String getArch() {
        return arch;
    }

    public void setArch(String arch) {
        this.arch = arch;
    }

    public String getMgmtIp() {
        return mgmtIp;
    }

    public void setMgmtIp(String mgmtIp) {
        this.mgmtIp = mgmtIp;
    }

    public String getDataIp100g() {
        return dataIp100g;
    }

    public void setDataIp100g(String dataIp100g) {
        this.dataIp100g = dataIp100g;
    }

    public String getBmcAddress() {
        return bmcAddress;
    }

    public void setBmcAddress(String bmcAddress) {
        this.bmcAddress = bmcAddress;
    }

    public String getCpuModel() {
        return cpuModel;
    }

    public void setCpuModel(String cpuModel) {
        this.cpuModel = cpuModel;
    }

    public Integer getCpuSockets() {
        return cpuSockets;
    }

    public void setCpuSockets(Integer cpuSockets) {
        this.cpuSockets = cpuSockets;
    }

    public Integer getCpuCoresTotal() {
        return cpuCoresTotal;
    }

    public void setCpuCoresTotal(Integer cpuCoresTotal) {
        this.cpuCoresTotal = cpuCoresTotal;
    }

    public Integer getMemoryTotalGb() {
        return memoryTotalGb;
    }

    public void setMemoryTotalGb(Integer memoryTotalGb) {
        this.memoryTotalGb = memoryTotalGb;
    }

    public Integer getExpectedDcuCount() {
        return expectedDcuCount;
    }

    public void setExpectedDcuCount(Integer expectedDcuCount) {
        this.expectedDcuCount = expectedDcuCount;
    }

    public String getExpectedDcuModel() {
        return expectedDcuModel;
    }

    public void setExpectedDcuModel(String expectedDcuModel) {
        this.expectedDcuModel = expectedDcuModel;
    }

    public String getLocalStorageDesc() {
        return localStorageDesc;
    }

    public void setLocalStorageDesc(String localStorageDesc) {
        this.localStorageDesc = localStorageDesc;
    }

    public String getNetworkDesc() {
        return networkDesc;
    }

    public void setNetworkDesc(String networkDesc) {
        this.networkDesc = networkDesc;
    }

    public String getOsVersion() {
        return osVersion;
    }

    public void setOsVersion(String osVersion) {
        this.osVersion = osVersion;
    }

    public String getDriverVersion() {
        return driverVersion;
    }

    public void setDriverVersion(String driverVersion) {
        this.driverVersion = driverVersion;
    }

    public String getDtkVersion() {
        return dtkVersion;
    }

    public void setDtkVersion(String dtkVersion) {
        this.dtkVersion = dtkVersion;
    }

    public String getDockerVersion() {
        return dockerVersion;
    }

    public void setDockerVersion(String dockerVersion) {
        this.dockerVersion = dockerVersion;
    }

    public String getSharedMountPath() {
        return sharedMountPath;
    }

    public void setSharedMountPath(String sharedMountPath) {
        this.sharedMountPath = sharedMountPath;
    }

    public String getDockerEndpoint() {
        return dockerEndpoint;
    }

    public void setDockerEndpoint(String dockerEndpoint) {
        this.dockerEndpoint = dockerEndpoint;
    }

    public String getDcuExporterUrl() {
        return dcuExporterUrl;
    }

    public void setDcuExporterUrl(String dcuExporterUrl) {
        this.dcuExporterUrl = dcuExporterUrl;
    }

    public String getTlsCredentialsEnc() {
        return tlsCredentialsEnc;
    }

    public void setTlsCredentialsEnc(String tlsCredentialsEnc) {
        this.tlsCredentialsEnc = tlsCredentialsEnc;
    }

    public String getAgentUrl() {
        return agentUrl;
    }

    public void setAgentUrl(String agentUrl) {
        this.agentUrl = agentUrl;
    }

    public String getAgentTokenEnc() {
        return agentTokenEnc;
    }

    public void setAgentTokenEnc(String agentTokenEnc) {
        this.agentTokenEnc = agentTokenEnc;
    }

    public String getAdminStatus() {
        return adminStatus;
    }

    public void setAdminStatus(String adminStatus) {
        this.adminStatus = adminStatus;
    }

    public String getHealthStatus() {
        return healthStatus;
    }

    public void setHealthStatus(String healthStatus) {
        this.healthStatus = healthStatus;
    }

    public Integer getConsecutiveProbeFailures() {
        return consecutiveProbeFailures;
    }

    public void setConsecutiveProbeFailures(Integer consecutiveProbeFailures) {
        this.consecutiveProbeFailures = consecutiveProbeFailures;
    }

    public Instant getLastProbeAt() {
        return lastProbeAt;
    }

    public void setLastProbeAt(Instant lastProbeAt) {
        this.lastProbeAt = lastProbeAt;
    }

    public Instant getLastProbeOkAt() {
        return lastProbeOkAt;
    }

    public void setLastProbeOkAt(Instant lastProbeOkAt) {
        this.lastProbeOkAt = lastProbeOkAt;
    }

    public String getLastProbeError() {
        return lastProbeError;
    }

    public void setLastProbeError(String lastProbeError) {
        this.lastProbeError = lastProbeError;
    }

    public Long getLockVersion() {
        return lockVersion;
    }

    public void setLockVersion(Long lockVersion) {
        this.lockVersion = lockVersion;
    }

    public String getRemark() {
        return remark;
    }

    public void setRemark(String remark) {
        this.remark = remark;
    }
}
