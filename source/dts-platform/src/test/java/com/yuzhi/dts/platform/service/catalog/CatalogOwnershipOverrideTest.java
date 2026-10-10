package com.yuzhi.dts.platform.service.catalog;
import static org.assertj.core.api.Assertions.*;
import com.yuzhi.dts.platform.domain.catalog.*;
import org.junit.jupiter.api.Test;

class CatalogOwnershipOverrideTest {
    @Test void unmaintainedExtensionsKeepTheExistingMetadataFallback() {
        var asset = new OpenMetadataAssetCache(); asset.setOwnerName("metadata-owner");
        var legacy = new CatalogDataset(); legacy.setOwner("legacy-owner"); legacy.setOwnerDept("1152");
        var extension = new CatalogAssetExtension();
        assertThat(CatalogAssetContractMapper.businessOwner(asset,extension,legacy)).isEqualTo("legacy-owner");
        assertThat(CatalogAssetContractMapper.ownerDepartment(extension,legacy)).isEqualTo("1152");
    }
    @Test void explicitClearsDoNotResurrectAnOldMetadataOwnerOrDepartment() {
        var asset = new OpenMetadataAssetCache(); asset.setOwnerName("metadata-owner");
        var legacy = new CatalogDataset(); legacy.setOwner("legacy-owner"); legacy.setOwnerDept("1152");
        var extension = new CatalogAssetExtension(); extension.setOwnershipOverridden(true);
        assertThat(CatalogAssetContractMapper.businessOwner(asset,extension,legacy)).isNull();
        assertThat(CatalogAssetContractMapper.ownerDepartment(extension,legacy)).isNull();
    }
}
