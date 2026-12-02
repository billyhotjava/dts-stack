package com.yuzhi.dts.platform.repository.catalog;

import com.yuzhi.dts.platform.domain.catalog.CatalogAssetCustomAttrValue;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface CatalogAssetCustomAttrValueRepository extends JpaRepository<CatalogAssetCustomAttrValue, UUID> {
    List<CatalogAssetCustomAttrValue> findByAssetIdOrderByTypeCodeAscAttrKeyAsc(UUID assetId);

    List<CatalogAssetCustomAttrValue> findByAssetIdAndTypeCodeOrderByAttrKeyAsc(UUID assetId, String typeCode);

    Optional<CatalogAssetCustomAttrValue> findByAssetIdAndTypeCodeAndAttrKey(UUID assetId, String typeCode, String attrKey);
}
