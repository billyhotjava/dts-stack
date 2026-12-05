package com.yuzhi.dts.platform.repository.catalog;

import com.yuzhi.dts.platform.domain.catalog.CatalogMetadataStaging;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface CatalogMetadataStagingRepository extends JpaRepository<CatalogMetadataStaging, UUID> {
    List<CatalogMetadataStaging> findByStatusOrderBySubmittedAtDesc(String status, Pageable pageable);

    List<CatalogMetadataStaging> findByActionTypeOrderBySubmittedAtDesc(String actionType, Pageable pageable);

    List<CatalogMetadataStaging> findByStatusAndActionTypeOrderBySubmittedAtDesc(String status, String actionType, Pageable pageable);

    List<CatalogMetadataStaging> findAllByOrderBySubmittedAtDesc(Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select batch from CatalogMetadataStaging batch where batch.id = :id")
    Optional<CatalogMetadataStaging> findForDecisionById(@Param("id") UUID id);

    Optional<CatalogMetadataStaging> findFirstBySourceTypeAndSourceIdAndStatusAndPayloadJson(
        String sourceType, String sourceId, String status, String payloadJson
    );

    Optional<CatalogMetadataStaging> findFirstBySourceTypeAndStatusOrderBySubmittedAtDesc(String sourceType, String status);

    @Query(value = "select pg_advisory_xact_lock(hashtextextended(:sourceKey, 0))", nativeQuery = true)
    Object lockSnapshotSource(@Param("sourceKey") String sourceKey);

    long countByStatus(String status);
}
