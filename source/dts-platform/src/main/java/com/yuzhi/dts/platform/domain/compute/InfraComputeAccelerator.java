package com.yuzhi.dts.platform.domain.compute;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "infra_compute_accelerator")
public class InfraComputeAccelerator implements Serializable {

    private static final long serialVersionUID = 1L;

    @Id
    @GeneratedValue
    @Column(name = "id", columnDefinition = "uuid")
    private UUID id;

    @Column(name = "node_id", nullable = false, columnDefinition = "uuid")
    private UUID nodeId;

    @Column(name = "device_index", nullable = false)
    private Integer deviceIndex;

    @Column(name = "bus_id", length = 64)
    private String busId;

    @Column(name = "card_device", length = 128)
    private String cardDevice;

    @Column(name = "render_device", length = 128)
    private String renderDevice;

    @Column(name = "topology_group", length = 64)
    private String topologyGroup;

    @Column(name = "model", length = 128)
    private String model;

    @Column(name = "vram_total_mb")
    private Integer vramTotalMb;

    @Column(name = "enabled", nullable = false)
    private Boolean enabled = Boolean.TRUE;

    @Column(name = "health_status", nullable = false, length = 32)
    private String healthStatus = "UNKNOWN";

    @Column(name = "updated_at")
    private Instant updatedAt;

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public UUID getNodeId() {
        return nodeId;
    }

    public void setNodeId(UUID nodeId) {
        this.nodeId = nodeId;
    }

    public Integer getDeviceIndex() {
        return deviceIndex;
    }

    public void setDeviceIndex(Integer deviceIndex) {
        this.deviceIndex = deviceIndex;
    }

    public String getBusId() {
        return busId;
    }

    public void setBusId(String busId) {
        this.busId = busId;
    }

    public String getCardDevice() {
        return cardDevice;
    }

    public void setCardDevice(String cardDevice) {
        this.cardDevice = cardDevice;
    }

    public String getRenderDevice() {
        return renderDevice;
    }

    public void setRenderDevice(String renderDevice) {
        this.renderDevice = renderDevice;
    }

    public String getTopologyGroup() {
        return topologyGroup;
    }

    public void setTopologyGroup(String topologyGroup) {
        this.topologyGroup = topologyGroup;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public Integer getVramTotalMb() {
        return vramTotalMb;
    }

    public void setVramTotalMb(Integer vramTotalMb) {
        this.vramTotalMb = vramTotalMb;
    }

    public Boolean getEnabled() {
        return enabled;
    }

    public void setEnabled(Boolean enabled) {
        this.enabled = enabled;
    }

    public String getHealthStatus() {
        return healthStatus;
    }

    public void setHealthStatus(String healthStatus) {
        this.healthStatus = healthStatus;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
