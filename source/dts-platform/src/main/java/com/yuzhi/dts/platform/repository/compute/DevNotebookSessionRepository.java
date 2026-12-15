package com.yuzhi.dts.platform.repository.compute;

import com.yuzhi.dts.platform.domain.compute.DevNotebookSession;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface DevNotebookSessionRepository extends JpaRepository<DevNotebookSession, UUID> {

    List<DevNotebookSession> findTop50ByOrderByCreatedDateDesc();

    List<DevNotebookSession> findTop20ByUsernameOrderByCreatedDateDesc(String username);

    List<DevNotebookSession> findByStatusIn(Collection<String> statuses);

    List<DevNotebookSession> findByNodeIdAndStatusIn(UUID nodeId, Collection<String> statuses);

    Optional<DevNotebookSession> findFirstBySwitchFromSessionIdAndStatusIn(UUID switchFromSessionId, Collection<String> statuses);

    boolean existsByNodeIdAndNodePortAndStatusIn(UUID nodeId, Integer nodePort, Collection<String> statuses);
}
