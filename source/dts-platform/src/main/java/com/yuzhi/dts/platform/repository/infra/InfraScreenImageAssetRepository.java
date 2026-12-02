package com.yuzhi.dts.platform.repository.infra;

import com.yuzhi.dts.platform.domain.infra.InfraScreenImageAsset;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface InfraScreenImageAssetRepository extends JpaRepository<InfraScreenImageAsset, UUID> {

    Optional<InfraScreenImageAsset> findByFilename(String filename);

    boolean existsByFilename(String filename);

    @Query("select a.filename from InfraScreenImageAsset a")
    Set<String> findAllFilenames();

    @Query(
        """
        select a from InfraScreenImageAsset a
        where (:category = '' or upper(a.category) = :category)
          and (:keyword = ''
               or lower(coalesce(a.displayName, '')) like :keywordPattern
               or lower(coalesce(a.originalName, '')) like :keywordPattern
               or lower(a.filename) like :keywordPattern)
        order by a.createdAt desc
        """
    )
    Page<InfraScreenImageAsset> search(
        @Param("category") String category,
        @Param("keyword") String keyword,
        @Param("keywordPattern") String keywordPattern,
        Pageable pageable
    );
}
