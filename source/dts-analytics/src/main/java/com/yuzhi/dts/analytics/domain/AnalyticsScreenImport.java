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

/**
 * One import of a screen JSON file (sprint108 F1). The latest row that is not reverted is the screen's current base:
 * its package text is what the next "import new revision" merges against.
 */
@Entity
@Table(name = "analytics_screen_import")
public class AnalyticsScreenImport implements Serializable {

    public static final String BASE_CREATE = "create";
    public static final String BASE_STORED = "stored";
    public static final String BASE_FILE = "file";
    public static final String BASE_NONE = "none";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private Long id;

    @Column(name = "screen_id", nullable = false)
    private Long screenId;

    @Column(name = "source_key", length = 128)
    private String sourceKey;

    @Column(name = "revision", length = 255)
    private String revision;

    @Column(name = "file_name", nullable = false, length = 255)
    private String fileName;

    @Column(name = "package_sha256", nullable = false, length = 64)
    private String packageSha256;

    @Column(name = "package_text", columnDefinition = "text")
    private String packageText;

    @Column(name = "before_config_json", columnDefinition = "text")
    private String beforeConfigJson;

    @Column(name = "base_import_id")
    private Long baseImportId;

    @Column(name = "base_source", nullable = false, length = 16)
    private String baseSource;

    @Column(name = "summary_json", columnDefinition = "text")
    private String summaryJson;

    @Column(name = "after_config_sha256", nullable = false, length = 64)
    private String afterConfigSha256;

    @Column(name = "imported_by", nullable = false)
    private Long importedBy;

    @Column(name = "imported_at", nullable = false)
    private Instant importedAt;

    @Column(name = "reverted_by")
    private Long revertedBy;

    @Column(name = "reverted_at")
    private Instant revertedAt;

    @PrePersist
    void onCreate() {
        if (importedAt == null) {
            importedAt = Instant.now();
        }
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getScreenId() {
        return screenId;
    }

    public void setScreenId(Long screenId) {
        this.screenId = screenId;
    }

    public String getSourceKey() {
        return sourceKey;
    }

    public void setSourceKey(String sourceKey) {
        this.sourceKey = sourceKey;
    }

    public String getRevision() {
        return revision;
    }

    public void setRevision(String revision) {
        this.revision = revision;
    }

    public String getFileName() {
        return fileName;
    }

    public void setFileName(String fileName) {
        this.fileName = fileName;
    }

    public String getPackageSha256() {
        return packageSha256;
    }

    public void setPackageSha256(String packageSha256) {
        this.packageSha256 = packageSha256;
    }

    public String getPackageText() {
        return packageText;
    }

    public void setPackageText(String packageText) {
        this.packageText = packageText;
    }

    public String getBeforeConfigJson() {
        return beforeConfigJson;
    }

    public void setBeforeConfigJson(String beforeConfigJson) {
        this.beforeConfigJson = beforeConfigJson;
    }

    public Long getBaseImportId() {
        return baseImportId;
    }

    public void setBaseImportId(Long baseImportId) {
        this.baseImportId = baseImportId;
    }

    public String getBaseSource() {
        return baseSource;
    }

    public void setBaseSource(String baseSource) {
        this.baseSource = baseSource;
    }

    public String getSummaryJson() {
        return summaryJson;
    }

    public void setSummaryJson(String summaryJson) {
        this.summaryJson = summaryJson;
    }

    public String getAfterConfigSha256() {
        return afterConfigSha256;
    }

    public void setAfterConfigSha256(String afterConfigSha256) {
        this.afterConfigSha256 = afterConfigSha256;
    }

    public Long getImportedBy() {
        return importedBy;
    }

    public void setImportedBy(Long importedBy) {
        this.importedBy = importedBy;
    }

    public Instant getImportedAt() {
        return importedAt;
    }

    public void setImportedAt(Instant importedAt) {
        this.importedAt = importedAt;
    }

    public Long getRevertedBy() {
        return revertedBy;
    }

    public void setRevertedBy(Long revertedBy) {
        this.revertedBy = revertedBy;
    }

    public Instant getRevertedAt() {
        return revertedAt;
    }

    public void setRevertedAt(Instant revertedAt) {
        this.revertedAt = revertedAt;
    }
}
