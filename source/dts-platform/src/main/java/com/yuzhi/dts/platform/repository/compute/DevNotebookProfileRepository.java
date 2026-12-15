package com.yuzhi.dts.platform.repository.compute;

import com.yuzhi.dts.platform.domain.compute.DevNotebookProfile;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface DevNotebookProfileRepository extends JpaRepository<DevNotebookProfile, UUID> {

    Optional<DevNotebookProfile> findByProfileCodeIgnoreCase(String profileCode);

    List<DevNotebookProfile> findAllByOrderBySortOrderAscProfileCodeAsc();

    List<DevNotebookProfile> findByEnabledTrueOrderBySortOrderAscProfileCodeAsc();
}
