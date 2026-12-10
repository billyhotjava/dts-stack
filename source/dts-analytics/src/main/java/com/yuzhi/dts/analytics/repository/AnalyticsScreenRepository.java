package com.yuzhi.dts.analytics.repository;

import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface AnalyticsScreenRepository extends JpaRepository<AnalyticsScreen, Long> {
    /** The shared draft write step locks the screen row first, so PUT, import merge and revert run one at a time. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM AnalyticsScreen s WHERE s.id = :id")
    Optional<AnalyticsScreen> findByIdForUpdate(@Param("id") Long id);

    /**
     * Background HTTP calls run outside a transaction; never merge their detached screen content.
     * updated_at is only the guard: a derived classification is not an edit, so it neither changes the
     * screen's modification time nor makes an editor opened earlier see a conflict.
     */
    @Modifying
    @Transactional
    @Query("""
        UPDATE AnalyticsScreen s
           SET s.classification = :level, s.manualClassificationFloor = :floor,
               s.classificationSnapshotId = :snapshotId, s.classificationSnapshotVersion = :snapshotVersion,
               s.classificationDerivedAt = :derivedAt, s.classificationEvidenceJson = :evidence
         WHERE s.id = :id AND s.archived = false AND s.updatedAt = :expectedUpdatedAt
        """)
    int updateBackgroundClassification(
        @Param("id") Long id,
        @Param("expectedUpdatedAt") Instant expectedUpdatedAt,
        @Param("level") String level,
        @Param("floor") String floor,
        @Param("snapshotId") String snapshotId,
        @Param("snapshotVersion") Long snapshotVersion,
        @Param("derivedAt") Instant derivedAt,
        @Param("evidence") String evidence
    );

    @Modifying
    @Query(value = "UPDATE analytics_screen SET display_order = :displayOrder WHERE id = :id AND archived = false", nativeQuery = true)
    int updateDisplayOrder(@Param("id") long id, @Param("displayOrder") Integer displayOrder);

    List<AnalyticsScreen> findAllByArchivedFalseOrderByIdDesc();

    List<AnalyticsScreen> findAllByCreatorIdAndArchivedTrueOrderByUpdatedAtDesc(Long creatorId);

    List<AnalyticsScreen> findAllByIdInAndArchivedFalse(List<Long> ids);

    @Query("SELECT s.id FROM AnalyticsScreen s WHERE s.creatorId = :creatorId AND s.archived = false")
    List<Long> findIdsByCreatorIdAndArchivedFalse(@Param("creatorId") Long creatorId);

    @Query("SELECT s.id FROM AnalyticsScreen s WHERE s.archived = false AND UPPER(s.classification) = 'PUBLIC'")
    List<Long> findPublicIds();

    /** Sprint-17: includes archived rows so dts-platform reconcile can flip enabled=false. */
    List<AnalyticsScreen> findAllByOrderByIdDesc();

    /**
     * Sprint-24 F4：大屏密级合规盘点。返回所有未归档且未设密级的大屏，供数据治理
     * 角色（见 MetabaseAuth.SCREEN_AUDITOR_ROLES）通过 /admin/unclassified 端点收敛
     * 存量未设密大屏。空字符串视为已设：历史 column 类型是 varchar 可能存空串，
     * 用 IS NULL OR LENGTH(TRIM())=0 兜底。
     */
    @Query(
        "SELECT s FROM AnalyticsScreen s " +
        "WHERE s.archived = false AND (s.classification IS NULL OR LENGTH(TRIM(s.classification)) = 0) " +
        "ORDER BY s.createdAt DESC"
    )
    List<AnalyticsScreen> findUnclassified();
}
