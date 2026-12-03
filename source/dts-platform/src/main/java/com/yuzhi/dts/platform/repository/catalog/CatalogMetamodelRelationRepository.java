package com.yuzhi.dts.platform.repository.catalog;

import com.yuzhi.dts.platform.domain.catalog.CatalogMetamodelRelation;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface CatalogMetamodelRelationRepository extends JpaRepository<CatalogMetamodelRelation, UUID> {
    List<CatalogMetamodelRelation> findAllByOrderByCodeAsc();

    Optional<CatalogMetamodelRelation> findByCode(String code);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from CatalogMetamodelRelation r where r.code = :code")
    Optional<CatalogMetamodelRelation> findForUpdateByCode(@Param("code") String code);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from CatalogMetamodelRelation r where r.id = :id")
    Optional<CatalogMetamodelRelation> findForUpdateById(@Param("id") UUID id);

    boolean existsByCode(String code);

    boolean existsBySourceTypeCodeOrTargetTypeCode(String sourceTypeCode, String targetTypeCode);

    List<CatalogMetamodelRelation> findBySourceTypeCodeOrTargetTypeCodeOrderByCodeAsc(String sourceTypeCode, String targetTypeCode);
}
