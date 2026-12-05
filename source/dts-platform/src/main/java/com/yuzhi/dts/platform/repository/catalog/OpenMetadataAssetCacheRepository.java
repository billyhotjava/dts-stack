package com.yuzhi.dts.platform.repository.catalog;

import com.yuzhi.dts.platform.domain.catalog.OpenMetadataAssetCache;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface OpenMetadataAssetCacheRepository
    extends JpaRepository<OpenMetadataAssetCache, UUID>, JpaSpecificationExecutor<OpenMetadataAssetCache> {
    Optional<OpenMetadataAssetCache> findFirstByFqnIgnoreCase(String fqn);

    Optional<OpenMetadataAssetCache> findFirstByOmEntityId(String omEntityId);

    @Query("select a.id as id, a.fqn as fqn, a.syncStatus as syncStatus from OpenMetadataAssetCache a")
    List<AssetSyncIdentity> findAllSyncIdentities();

    /** Transaction-scoped lock so that only one platform instance synchronizes OpenMetadata at a time. */
    @Query(value = "select pg_try_advisory_xact_lock(hashtextextended(:lockKey, 0))", nativeQuery = true)
    boolean tryLockSync(@Param("lockKey") String lockKey);

    interface AssetSyncIdentity {
        UUID getId();

        String getFqn();

        String getSyncStatus();
    }
}
