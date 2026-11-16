package com.yuzhi.dts.admin.repository;

import com.yuzhi.dts.admin.domain.PersonImportRecord;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

@Repository
public interface PersonImportRecordRepository extends JpaRepository<PersonImportRecord, Long> {
    List<PersonImportRecord> findByBatchIdOrderByIdAsc(Long batchId);

    /** The newest successfully applied MDM record of each Keycloak user; it keeps the fields MDM pushed as is. */
    @Query(
        value = "select distinct on (r.keycloak_user_id) r.* from person_import_record r" +
        " join person_import_batch b on b.id = r.batch_id" +
        " where b.source_type = 'MDM' and r.status = 'SUCCESS' and r.keycloak_user_id is not null" +
        " order by r.keycloak_user_id, r.id desc",
        nativeQuery = true
    )
    List<PersonImportRecord> findLatestAppliedMdmRecords();
}
