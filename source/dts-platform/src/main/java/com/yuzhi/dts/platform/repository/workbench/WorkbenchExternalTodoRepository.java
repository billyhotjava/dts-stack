package com.yuzhi.dts.platform.repository.workbench;

import com.yuzhi.dts.platform.domain.workbench.WorkbenchExternalTodo;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface WorkbenchExternalTodoRepository extends JpaRepository<WorkbenchExternalTodo, UUID> {
    Optional<WorkbenchExternalTodo> findBySourceSystemAndExternalTaskId(String sourceSystem, String externalTaskId);

    List<WorkbenchExternalTodo> findByStatusOrderByUpdatedAtDesc(String status);
}
