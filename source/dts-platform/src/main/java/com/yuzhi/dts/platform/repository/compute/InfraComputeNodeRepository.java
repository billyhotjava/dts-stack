package com.yuzhi.dts.platform.repository.compute;

import com.yuzhi.dts.platform.domain.compute.InfraComputeNode;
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
public interface InfraComputeNodeRepository extends JpaRepository<InfraComputeNode, UUID> {

    Optional<InfraComputeNode> findByNodeCodeIgnoreCase(String nodeCode);

    List<InfraComputeNode> findAllByOrderByNodeRoleAscNodeCodeAsc();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select n from InfraComputeNode n where n.id = :id")
    Optional<InfraComputeNode> findByIdForUpdate(@Param("id") UUID id);
}
