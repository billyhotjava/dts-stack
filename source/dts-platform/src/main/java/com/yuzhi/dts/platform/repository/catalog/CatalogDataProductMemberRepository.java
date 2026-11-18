package com.yuzhi.dts.platform.repository.catalog;

import com.yuzhi.dts.platform.domain.catalog.CatalogDataProductMember;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface CatalogDataProductMemberRepository extends JpaRepository<CatalogDataProductMember, UUID> {
    List<CatalogDataProductMember> findByProductIdOrderBySortOrderAsc(UUID productId);

    /** Rows of {productId, assetType, count} for the given products. */
    @Query(
        "select m.productId, m.assetType, count(m) from CatalogDataProductMember m where m.productId in :productIds group by m.productId, m.assetType"
    )
    List<Object[]> countByProduct(Collection<UUID> productIds);

    long countByProductIdAndAssetTypeNot(UUID productId, String assetType);

    @Modifying
    @Query("delete from CatalogDataProductMember m where m.productId = :productId")
    void deleteByProductId(UUID productId);
}
