package com.yuzhi.dts.platform.repository.catalog;

import com.yuzhi.dts.platform.domain.catalog.CatalogAssetRelationInstance;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface CatalogAssetRelationInstanceRepository extends JpaRepository<CatalogAssetRelationInstance, UUID> {
    List<CatalogAssetRelationInstance> findBySourceAssetIdOrTargetAssetIdOrderByCreatedAtDesc(UUID sourceAssetId, UUID targetAssetId);

    List<CatalogAssetRelationInstance> findBySourceAssetId(UUID sourceAssetId);

    List<CatalogAssetRelationInstance> findByTargetAssetId(UUID targetAssetId);

    Optional<CatalogAssetRelationInstance> findByRelationCodeAndSourceAssetIdAndTargetAssetId(
        String relationCode,
        UUID sourceAssetId,
        UUID targetAssetId
    );

    boolean existsByRelationCodeAndSourceAssetId(String relationCode, UUID sourceAssetId);

    boolean existsByRelationCodeAndTargetAssetId(String relationCode, UUID targetAssetId);

    @Query("select i.sourceAssetId as sourceAssetId, i.targetAssetId as targetAssetId from CatalogAssetRelationInstance i where i.relationCode = :code")
    List<RelationEndpoints> findEndpointsByRelationCode(@Param("code") String relationCode);

    boolean existsByRelationCode(String relationCode);

    interface RelationEndpoints {
        UUID getSourceAssetId();

        UUID getTargetAssetId();
    }
}
