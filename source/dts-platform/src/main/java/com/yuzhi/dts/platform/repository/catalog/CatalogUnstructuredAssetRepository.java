package com.yuzhi.dts.platform.repository.catalog;

import com.yuzhi.dts.platform.domain.catalog.CatalogUnstructuredAsset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface CatalogUnstructuredAssetRepository
    extends JpaRepository<CatalogUnstructuredAsset, UUID>, JpaSpecificationExecutor<CatalogUnstructuredAsset> {

    Optional<CatalogUnstructuredAsset> findByIdAndStatus(UUID id, String status);

    List<CatalogUnstructuredAsset> findByStatusOrderByCreatedDateDesc(String status);

    List<CatalogUnstructuredAsset> findBySha256AndStatus(String sha256, String status);

    @Query(
        """
        select a from CatalogUnstructuredAsset a
        where a.status = :status
          and (:category = '' or upper(a.category) = :category)
          and (:dataLevel = '' or upper(a.dataLevel) = :dataLevel)
          and (:keyword = ''
               or lower(coalesce(a.name, '')) like :keywordPattern
               or lower(coalesce(a.originalFilename, '')) like :keywordPattern
               or lower(coalesce(a.tags, '')) like :keywordPattern
               or lower(coalesce(a.description, '')) like :keywordPattern
               or lower(coalesce(a.sha256, '')) like :keywordPattern)
        order by a.createdDate desc
        """
    )
    List<CatalogUnstructuredAsset> searchByStatus(
        @Param("status") String status,
        @Param("category") String category,
        @Param("dataLevel") String dataLevel,
        @Param("keyword") String keyword,
        @Param("keywordPattern") String keywordPattern
    );
}
