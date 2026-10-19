package com.yuzhi.dts.platform.service.modeling.imports;

import static org.assertj.core.api.Assertions.*;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class ModelImportRetentionPolicyTest {
    @Test void usesSevenDaysByDefaultAndHonorsABoundedConfiguration() {
        assertThat(new ModelImportRetentionPolicy().ttl()).isEqualTo(Duration.ofDays(7));
        assertThat(new ModelImportRetentionPolicy("30m").ttl()).isEqualTo(Duration.ofMinutes(30));
    }
    @Test void rejectsAnUnboundedOrTooShortWindow() {
        assertThatThrownBy(() -> new ModelImportRetentionPolicy("P8D")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ModelImportRetentionPolicy("1s")).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void acceptsOldProofWindowsButRejectsOverflowAndInvalidWindows() {
        assertThat(ModelImportRetentionPolicy.validProofWindow(1, 1801)).isTrue();
        assertThat(ModelImportRetentionPolicy.validProofWindow(1, 1)).isFalse();
        assertThat(ModelImportRetentionPolicy.validProofWindow(Long.MIN_VALUE, Long.MAX_VALUE)).isFalse();
        assertThat(ModelImportRetentionPolicy.validProofWindow(0, Duration.ofDays(8).toSeconds())).isFalse();
    }
}
