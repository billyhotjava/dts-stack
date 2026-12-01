package com.yuzhi.dts.admin.repository;

import com.yuzhi.dts.admin.domain.AdminDeptMigrationRowLog;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface AdminDeptMigrationRowLogRepository extends JpaRepository<AdminDeptMigrationRowLog, Long> {
    List<AdminDeptMigrationRowLog> findByBatchIdOrderByIdDesc(String batchId);

    List<AdminDeptMigrationRowLog> findByBatchIdOrderByIdAsc(String batchId);

    boolean existsByBatchIdAndTableNameAndRowPkAndStatus(String batchId, String tableName, String rowPk, String status);
}
