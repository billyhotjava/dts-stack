package com.yuzhi.dts.platform.repository.security;

import com.yuzhi.dts.platform.domain.security.SecurityMaskingJob;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface SecurityMaskingJobRepository extends JpaRepository<SecurityMaskingJob, UUID> {
    List<SecurityMaskingJob> findAllByOrderByUpdatedAtDesc();
}
