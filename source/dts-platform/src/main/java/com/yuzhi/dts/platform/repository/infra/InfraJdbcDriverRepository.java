package com.yuzhi.dts.platform.repository.infra;

import com.yuzhi.dts.platform.domain.infra.InfraJdbcDriver;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public interface InfraJdbcDriverRepository extends JpaRepository<InfraJdbcDriver, UUID> {
    Optional<InfraJdbcDriver> findByFileNameIgnoreCase(String fileName);

    // Concurrent directory scans must not abort their caller's transaction on an existing file.
    @Modifying
    @Transactional
    @Query(
        value = """
        insert into infra_jdbc_driver (
            id, file_name, file_path, driver_class, version, jdk_spec,
            created_by, created_date, last_modified_by, last_modified_date
        ) values (
            :id, :fileName, :filePath, :driverClass, :version, :jdkSpec,
            :actor, :now, :actor, :now
        )
        on conflict (file_name) do nothing
        """,
        nativeQuery = true
    )
    int insertIfAbsent(
        @Param("id") UUID id,
        @Param("fileName") String fileName,
        @Param("filePath") String filePath,
        @Param("driverClass") String driverClass,
        @Param("version") String version,
        @Param("jdkSpec") String jdkSpec,
        @Param("actor") String actor,
        @Param("now") Instant now
    );
}
