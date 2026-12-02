package com.yuzhi.dts.platform.service.catalog;

import com.yuzhi.dts.platform.domain.catalog.CatalogMetadataStaging;

/** Applies the captured metadata in the approval transaction without querying the source again. */
public interface CatalogMetadataSnapshotPublisher {
    String snapshotSourceType();

    void publishMetadataSnapshot(CatalogMetadataStaging batch, Object snapshot);
}
