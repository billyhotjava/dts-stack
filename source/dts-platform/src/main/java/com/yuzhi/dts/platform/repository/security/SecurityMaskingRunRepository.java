package com.yuzhi.dts.platform.repository.security;

import com.yuzhi.dts.platform.domain.security.SecurityMaskingRun;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface SecurityMaskingRunRepository extends JpaRepository<SecurityMaskingRun, UUID> {
    List<SecurityMaskingRun> findTop50ByJobIdOrderByStartedAtDesc(UUID jobId);
}
