package com.yuzhi.dts.analytics.repository;

import com.yuzhi.dts.analytics.domain.AnalyticsScreenDeptMigrationRecord;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AnalyticsScreenDeptMigrationRecordRepository
    extends JpaRepository<AnalyticsScreenDeptMigrationRecord, Long> {

    List<AnalyticsScreenDeptMigrationRecord> findAllByBatchIdOrderByScreenIdAsc(String batchId);

    List<AnalyticsScreenDeptMigrationRecord> findAllByScreenIdOrderByAppliedAtDesc(Long screenId);

    boolean existsByBatchId(String batchId);
}
