package com.yuzhi.dts.platform.repository.catalog;

import com.yuzhi.dts.platform.domain.catalog.CatalogMetamodelRelation;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface CatalogMetamodelRelationRepository extends JpaRepository<CatalogMetamodelRelation, UUID> {
    List<CatalogMetamodelRelation> findAllByOrderByCodeAsc();

    Optional<CatalogMetamodelRelation> findByCode(String code);

    boolean existsByCode(String code);

    boolean existsBySourceTypeCodeOrTargetTypeCode(String sourceTypeCode, String targetTypeCode);

    List<CatalogMetamodelRelation> findBySourceTypeCodeOrTargetTypeCodeOrderByCodeAsc(String sourceTypeCode, String targetTypeCode);
}
