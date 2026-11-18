package com.yuzhi.dts.analytics.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Entity
@Table(name = "analytics_screen_access")
public class AnalyticsScreenAccess implements Serializable {

    @Id
    @Column(name = "id", nullable = false)
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "screen_id", nullable = false)
    private Long screenId;

    /** "USER" or "ROLE" */
    @Column(name = "grantee_type", nullable = false, length = 10)
    private String granteeType;

    /** For USER: String.valueOf(analyticsUser.id). For ROLE: role name string. */
    @Column(name = "grantee_id", nullable = false, length = 200)
    private String granteeId;

    /** "OWNER", "MANAGER", or "VIEWER" */
    @Column(name = "permission", nullable = false, length = 10)
    private String permission;

    @Column(name = "granted_by")
    private Long grantedBy;

    @Column(name = "granted_at", nullable = false)
    private Instant grantedAt;

    /**
     * 大屏密级越级共享：true 表示授予 grantee 越级查看权限——当 caller
     * 人员密级低于 screen.classification 时仍允许通过 ScreenPermissionService.snapshot()。
     * 仅对 VIEWER 类 grant 有意义（OWNER/MANAGER 本就豁免密级，业务层强制 false）。
     * 默认 false 不影响历史数据。
     */
    @Column(name = "level_override", nullable = false)
    private boolean levelOverride = false;

    @Column(name = "extra_dept_codes", length = 2048)
    private String extraDeptCodes;

    @PrePersist
    void onCreate() {
        if (grantedAt == null) {
            grantedAt = Instant.now();
        }
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Long getScreenId() { return screenId; }
    public void setScreenId(Long screenId) { this.screenId = screenId; }

    public String getGranteeType() { return granteeType; }
    public void setGranteeType(String granteeType) { this.granteeType = granteeType; }

    public String getGranteeId() { return granteeId; }
    public void setGranteeId(String granteeId) { this.granteeId = granteeId; }

    public String getPermission() { return permission; }
    public void setPermission(String permission) { this.permission = permission; }

    public Long getGrantedBy() { return grantedBy; }
    public void setGrantedBy(Long grantedBy) { this.grantedBy = grantedBy; }

    public Instant getGrantedAt() { return grantedAt; }
    public void setGrantedAt(Instant grantedAt) { this.grantedAt = grantedAt; }

    public boolean isLevelOverride() { return levelOverride; }
    public void setLevelOverride(boolean levelOverride) { this.levelOverride = levelOverride; }

    public String getExtraDeptCodes() { return extraDeptCodes; }
    public void setExtraDeptCodes(String extraDeptCodes) { this.extraDeptCodes = extraDeptCodes; }

    public List<String> getExtraDeptCodesList() {
        if (extraDeptCodes == null || extraDeptCodes.isBlank()) {
            return List.of();
        }
        Set<String> codes = new LinkedHashSet<>();
        for (String token : extraDeptCodes.split(",")) {
            if (token != null && !token.isBlank()) {
                codes.add(token.trim());
            }
        }
        return codes.isEmpty() ? List.of() : List.copyOf(codes);
    }

    public void setExtraDeptCodesList(Collection<String> deptCodes) {
        if (deptCodes == null || deptCodes.isEmpty()) {
            this.extraDeptCodes = null;
            return;
        }
        List<String> normalized = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String code : deptCodes) {
            if (code == null || code.isBlank()) {
                continue;
            }
            String trimmed = code.trim();
            if (seen.add(trimmed)) {
                normalized.add(trimmed);
            }
        }
        this.extraDeptCodes = normalized.isEmpty() ? null : String.join(",", normalized);
    }
}
