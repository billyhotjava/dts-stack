package com.yuzhi.dts.platform.repository.catalog;

import com.yuzhi.dts.platform.domain.catalog.CatalogMetamodelType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface CatalogMetamodelTypeRepository extends JpaRepository<CatalogMetamodelType, UUID> {
    Optional<CatalogMetamodelType> findByCode(String code);

    boolean existsByCode(String code);

    boolean existsByParentTypeCode(String parentTypeCode);

    List<CatalogMetamodelType> findAllByOrderByBuiltinDescCategoryAscCodeAsc();

    List<CatalogMetamodelType> findByCategoryOrderByBuiltinDescCodeAsc(String category);

    List<CatalogMetamodelType> findByEnabledTrueOrderByBuiltinDescCategoryAscCodeAsc();
}
