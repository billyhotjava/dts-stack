package com.yuzhi.dts.analytics.repository;

import com.yuzhi.dts.analytics.domain.AnalyticsScreenImport;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AnalyticsScreenImportRepository extends JpaRepository<AnalyticsScreenImport, Long> {

    /** One import without its two JSON texts; the list and the cleanup never load them. */
    record Summary(
        Long id,
        Long screenId,
        String sourceKey,
        String revision,
        String fileName,
        String packageSha256,
        Long baseImportId,
        String baseSource,
        String summaryJson,
        String afterConfigSha256,
        Long importedBy,
        Instant importedAt,
        Long revertedBy,
        Instant revertedAt,
        boolean packageAvailable,
        boolean beforeAvailable
    ) {}

    /** The current base: the latest import of the screen that is not reverted. */
    Optional<AnalyticsScreenImport> findFirstByScreenIdAndRevertedAtIsNullOrderByIdDesc(Long screenId);

    Optional<AnalyticsScreenImport> findByIdAndScreenId(Long id, Long screenId);

    long countByScreenId(Long screenId);

    @Query("""
        SELECT new com.yuzhi.dts.analytics.repository.AnalyticsScreenImportRepository$Summary(
               i.id, i.screenId, i.sourceKey, i.revision, i.fileName, i.packageSha256, i.baseImportId, i.baseSource,
               i.summaryJson, i.afterConfigSha256, i.importedBy, i.importedAt, i.revertedBy, i.revertedAt,
               CASE WHEN i.packageText IS NULL THEN false ELSE true END,
               CASE WHEN i.beforeConfigJson IS NULL THEN false ELSE true END)
          FROM AnalyticsScreenImport i
         WHERE i.screenId = :screenId
         ORDER BY i.id DESC
        """)
    List<Summary> findSummaries(@Param("screenId") Long screenId, Pageable pageable);

    /** For each screen whose current base came from this source, that base; one query, newest first. */
    @Query("""
        SELECT new com.yuzhi.dts.analytics.repository.AnalyticsScreenImportRepository$Summary(
               i.id, i.screenId, i.sourceKey, i.revision, i.fileName, i.packageSha256, i.baseImportId, i.baseSource,
               i.summaryJson, i.afterConfigSha256, i.importedBy, i.importedAt, i.revertedBy, i.revertedAt,
               CASE WHEN i.packageText IS NULL THEN false ELSE true END,
               CASE WHEN i.beforeConfigJson IS NULL THEN false ELSE true END)
          FROM AnalyticsScreenImport i
         WHERE i.sourceKey = :sourceKey
           AND i.revertedAt IS NULL
           AND i.id = (SELECT MAX(j.id) FROM AnalyticsScreenImport j WHERE j.screenId = i.screenId AND j.revertedAt IS NULL)
         ORDER BY i.importedAt DESC
        """)
    List<Summary> findCurrentBasesBySourceKey(@Param("sourceKey") String sourceKey, Pageable pageable);

    @Modifying(flushAutomatically = true)
    @Query("UPDATE AnalyticsScreenImport i SET i.packageText = NULL, i.beforeConfigJson = NULL WHERE i.id IN :ids")
    int clearTexts(@Param("ids") Collection<Long> ids);

    @Modifying(flushAutomatically = true)
    @Query("UPDATE AnalyticsScreenImport i SET i.beforeConfigJson = NULL WHERE i.id IN :ids")
    int clearBeforeConfig(@Param("ids") Collection<Long> ids);
}
