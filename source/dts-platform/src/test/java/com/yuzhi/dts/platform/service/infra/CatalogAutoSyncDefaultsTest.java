package com.yuzhi.dts.platform.service.infra;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.platform.config.CatalogFeatureProperties;
import org.junit.jupiter.api.Test;

class CatalogAutoSyncDefaultsTest {

    @Test
    void automaticCollectionIsEnabledByDefaultAndCanBeDisabled() {
        CatalogFeatureProperties features = new CatalogFeatureProperties();
        assertThat(features.isAutoSyncEnabled()).isTrue();
        features.setAutoSyncEnabled(false);
        assertThat(features.isAutoSyncEnabled()).isFalse();
    }
}
