package com.yuzhi.dts.platform.repository.compute;

import com.yuzhi.dts.platform.domain.compute.InfraComputeAccelerator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface InfraComputeAcceleratorRepository extends JpaRepository<InfraComputeAccelerator, UUID> {

    List<InfraComputeAccelerator> findByNodeIdOrderByDeviceIndexAsc(UUID nodeId);

    Optional<InfraComputeAccelerator> findByNodeIdAndDeviceIndex(UUID nodeId, Integer deviceIndex);

    List<InfraComputeAccelerator> findByNodeIdInOrderByNodeIdAscDeviceIndexAsc(List<UUID> nodeIds);
}
