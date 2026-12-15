package com.yuzhi.dts.platform.repository.compute;

import com.yuzhi.dts.platform.domain.compute.InfraNotebookHubConfig;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface InfraNotebookHubConfigRepository extends JpaRepository<InfraNotebookHubConfig, UUID> {

    Optional<InfraNotebookHubConfig> findByConfigKey(String configKey);
}
