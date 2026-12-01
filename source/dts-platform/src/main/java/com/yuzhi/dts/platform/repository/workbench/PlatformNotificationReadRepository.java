package com.yuzhi.dts.platform.repository.workbench;

import com.yuzhi.dts.platform.domain.workbench.PlatformNotificationRead;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface PlatformNotificationReadRepository extends JpaRepository<PlatformNotificationRead, UUID> {
    List<PlatformNotificationRead> findByUserLogin(String userLogin);

    Optional<PlatformNotificationRead> findByUserLoginAndSourceTypeAndSourceId(
        String userLogin,
        String sourceType,
        String sourceId
    );
}
