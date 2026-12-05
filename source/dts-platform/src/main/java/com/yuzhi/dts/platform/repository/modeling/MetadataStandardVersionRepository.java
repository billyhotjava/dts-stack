package com.yuzhi.dts.platform.repository.modeling;

import com.yuzhi.dts.platform.domain.modeling.MetadataStandardVersion;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface MetadataStandardVersionRepository extends JpaRepository<MetadataStandardVersion, UUID> {
    List<MetadataStandardVersion> findByStandardIdOrderBySnapshotAtDescVersionDesc(UUID standardId);

    void deleteByStandardId(UUID standardId);
}
