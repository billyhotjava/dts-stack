package com.yuzhi.dts.platform.repository.security;

import com.yuzhi.dts.platform.domain.security.SecuritySensitiveFinding;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface SecuritySensitiveFindingRepository extends JpaRepository<SecuritySensitiveFinding, UUID> {
    List<SecuritySensitiveFinding> findByDatasetIdOrderByScannedAtDesc(UUID datasetId);

    List<SecuritySensitiveFinding> findAllByOrderByScannedAtDesc();

    void deleteByDatasetIdAndStatus(UUID datasetId, String status);
}
