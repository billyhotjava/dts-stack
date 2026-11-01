package com.yuzhi.dts.admin.service.audit;

import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AdminAuditActorIdentityTest {
    @ParameterizedTest
    @CsvSource({"_system:scheduler,系统定时任务", "_system:airflow,工作流调度任务", "_system:ingestion,数据接入任务",
        "_system:semantic-publish,平台语义同步任务", "_system:liquibase,系统迁移", "service:dts-platform,系统服务任务"})
    void machineNamesAreReadableWithoutChangingTheirOriginalId(String actor, String display) {
        assertThat(AuditActorIdentity.isSystem(actor)).isTrue();
        assertThat(AuditActorIdentity.displayName(actor)).isEqualTo(display);
    }
    @Test void humanAndFailedLoginNamesRemainHumanCandidates() {
        assertThat(AuditActorIdentity.isSystem("sysadmin")).isFalse();
        assertThat(AuditActorIdentity.isSystem("biadmin")).isFalse();
        assertThat(AuditActorIdentity.isSystem(null)).isFalse();
        assertThat(AuditActorIdentity.normalizeFilter(null)).isNull();
        assertThat(AuditActorIdentity.normalizeFilter(" ")).isNull();
        assertThat(AuditActorIdentity.normalizeFilter(" human ")).isEqualTo("HUMAN");
        assertThat(AuditActorIdentity.normalizeFilter(" system ")).isEqualTo("SYSTEM");
        assertThatThrownBy(() -> AuditActorIdentity.normalizeFilter("ALL_USERS_IGNORE_SCOPE"))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class).hasMessageContaining("400");
    }
}
