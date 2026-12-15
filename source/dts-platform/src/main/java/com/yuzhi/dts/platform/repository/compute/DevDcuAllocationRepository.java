package com.yuzhi.dts.platform.repository.compute;

import com.yuzhi.dts.platform.domain.compute.DevDcuAllocation;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface DevDcuAllocationRepository extends JpaRepository<DevDcuAllocation, UUID> {

    List<DevDcuAllocation> findByReleasedAtIsNull();

    List<DevDcuAllocation> findByNodeIdAndReleasedAtIsNull(UUID nodeId);

    List<DevDcuAllocation> findBySessionIdAndReleasedAtIsNull(UUID sessionId);

    List<DevDcuAllocation> findBySessionId(UUID sessionId);

    boolean existsByNodeIdAndReleasedAtIsNull(UUID nodeId);
}
