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
@Table(name = "dev_notebook_profile")
public class DevNotebookProfile extends AbstractAuditingEntity<UUID> implements Serializable {

    private static final long serialVersionUID = 1L;

    @Id
    @GeneratedValue
    @Column(name = "id", columnDefinition = "uuid")
    private UUID id;

    @Column(name = "profile_code", nullable = false, unique = true, length = 64)
    private String profileCode;

    @Column(name = "display_name", nullable = false, length = 128)
    private String displayName;

    @Column(name = "category", nullable = false, length = 32)
    private String category = "CPU_LITE";

    @Column(name = "image_ref", nullable = false, length = 255)
    private String imageRef;

    @Column(name = "cpu_limit", nullable = false)
    private Integer cpuLimit = 4;

    @Column(name = "memory_limit_gb", nullable = false)
    private Integer memoryLimitGb = 16;

    @Column(name = "shm_size_gb", nullable = false)
    private Integer shmSizeGb = 8;

    @Column(name = "dcu_count", nullable = false)
    private Integer dcuCount = 0;

    @Column(name = "debug_capabilities", nullable = false)
    private Boolean debugCapabilities = Boolean.FALSE;

    @Column(name = "idle_timeout_minutes", nullable = false)
    private Integer idleTimeoutMinutes = 120;

    @Column(name = "enabled", nullable = false)
    private Boolean enabled = Boolean.TRUE;

    @Column(name = "sort_order", nullable = false)
    private Integer sortOrder = 10;

    @Override
    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public String getProfileCode() {
        return profileCode;
    }

    public void setProfileCode(String profileCode) {
        this.profileCode = profileCode;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public String getCategory() {
        return category;
    }

    public void setCategory(String category) {
        this.category = category;
    }

    public String getImageRef() {
        return imageRef;
    }

    public void setImageRef(String imageRef) {
        this.imageRef = imageRef;
    }

    public Integer getCpuLimit() {
        return cpuLimit;
    }

    public void setCpuLimit(Integer cpuLimit) {
        this.cpuLimit = cpuLimit;
    }

    public Integer getMemoryLimitGb() {
        return memoryLimitGb;
    }

    public void setMemoryLimitGb(Integer memoryLimitGb) {
        this.memoryLimitGb = memoryLimitGb;
    }

    public Integer getShmSizeGb() {
        return shmSizeGb;
    }

    public void setShmSizeGb(Integer shmSizeGb) {
        this.shmSizeGb = shmSizeGb;
    }

    public Integer getDcuCount() {
        return dcuCount;
    }

    public void setDcuCount(Integer dcuCount) {
        this.dcuCount = dcuCount;
    }

    public Boolean getDebugCapabilities() {
        return debugCapabilities;
    }

    public void setDebugCapabilities(Boolean debugCapabilities) {
        this.debugCapabilities = debugCapabilities;
    }

    public Integer getIdleTimeoutMinutes() {
        return idleTimeoutMinutes;
    }

    public void setIdleTimeoutMinutes(Integer idleTimeoutMinutes) {
        this.idleTimeoutMinutes = idleTimeoutMinutes;
    }

    public Boolean getEnabled() {
        return enabled;
    }

    public void setEnabled(Boolean enabled) {
        this.enabled = enabled;
    }

    public Integer getSortOrder() {
        return sortOrder;
    }

    public void setSortOrder(Integer sortOrder) {
        this.sortOrder = sortOrder;
    }
}
