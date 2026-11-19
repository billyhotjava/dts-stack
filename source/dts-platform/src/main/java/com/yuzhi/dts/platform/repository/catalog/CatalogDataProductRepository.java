package com.yuzhi.dts.platform.repository.catalog;

import java.util.Optional;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataProduct;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface CatalogDataProductRepository extends JpaRepository<CatalogDataProduct, UUID> {
	boolean existsByCodeIgnoreCase(String code);

	/** {@code keyword} is a lower-case LIKE pattern or null; {@code status} is an exact status or null. */
	@Query(
		"select p from CatalogDataProduct p where (:status is null or p.status = :status) " +
		"and (:keyword is null or lower(p.name) like :keyword or lower(p.code) like :keyword)"
	)
	Page<CatalogDataProduct> search(String keyword, String status, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from CatalogDataProduct p where p.id = :id")
    Optional<CatalogDataProduct> lockById(UUID id);

}
