package com.yuzhi.dts.platform.repository.catalog;

import com.yuzhi.dts.platform.domain.catalog.CatalogMetadataStaging;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface CatalogMetadataStagingRepository extends JpaRepository<CatalogMetadataStaging, UUID> {
    List<CatalogMetadataStaging> findByStatusOrderBySubmittedAtDesc(String status, Pageable pageable);

    List<CatalogMetadataStaging> findByActionTypeOrderBySubmittedAtDesc(String actionType, Pageable pageable);

    List<CatalogMetadataStaging> findByStatusAndActionTypeOrderBySubmittedAtDesc(String status, String actionType, Pageable pageable);

    List<CatalogMetadataStaging> findAllByOrderBySubmittedAtDesc(Pageable pageable);

    long countByStatus(String status);
}
