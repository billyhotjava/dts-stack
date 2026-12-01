package com.yuzhi.dts.mdm.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.mdm.domain.MaintenanceAuthorityGuard.MdmStatusSignal;
import com.yuzhi.dts.mdm.domain.MaintenanceAuthorityGuard.OrgSyncDecision;
import com.yuzhi.dts.mdm.domain.MaintenanceAuthorityGuard.PersonSyncDecision;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class MaintenanceAuthorityGuardTest {

    private static final Instant T0 = Instant.parse("2026-11-16T02:00:00Z");

    @Test
    void parsesExplicitEnabledDisabledAndUnknownSignals() {
        assertThat(MaintenanceAuthorityGuard.parseMdmStatus(1)).isEqualTo(MdmStatusSignal.EXPLICIT_ENABLED);
        assertThat(MaintenanceAuthorityGuard.parseMdmStatus("ACTIVE")).isEqualTo(MdmStatusSignal.EXPLICIT_ENABLED);
        assertThat(MaintenanceAuthorityGuard.parseMdmStatus("in-service")).isEqualTo(MdmStatusSignal.EXPLICIT_ENABLED);
        assertThat(MaintenanceAuthorityGuard.parseMdmStatus(0)).isEqualTo(MdmStatusSignal.EXPLICIT_DISABLED);
        assertThat(MaintenanceAuthorityGuard.parseMdmStatus("TERMINATED")).isEqualTo(MdmStatusSignal.EXPLICIT_DISABLED);
        assertThat(MaintenanceAuthorityGuard.parseMdmStatus(null)).isEqualTo(MdmStatusSignal.MISSING_OR_UNKNOWN);
        assertThat(MaintenanceAuthorityGuard.parseMdmStatus("   ")).isEqualTo(MdmStatusSignal.MISSING_OR_UNKNOWN);
        assertThat(MaintenanceAuthorityGuard.parseMdmStatus("MYSTERY_CODE")).isEqualTo(MdmStatusSignal.MISSING_OR_UNKNOWN);
        assertThat(MaintenanceAuthorityGuard.parseMdmStatus(9)).isEqualTo(MdmStatusSignal.MISSING_OR_UNKNOWN);
    }

    @Test
    void missingOrUnknownMdmStatusNeverStealsLocalOwnership() {
        MdmPerson mdmPersonUnderLocalCare = person("MDM", "LOCAL", 0, 1);

        PersonSyncDecision missing = MaintenanceAuthorityGuard.resolvePersonSync(
            mdmPersonUnderLocalCare,
            MdmStatusSignal.MISSING_OR_UNKNOWN
        );
        assertThat(missing.canOverwriteFields()).isFalse();
        assertThat(missing.nextMaintenanceOwner()).isEqualTo("LOCAL");

        PersonSyncDecision disabled = MaintenanceAuthorityGuard.resolvePersonSync(
            mdmPersonUnderLocalCare,
            MdmStatusSignal.EXPLICIT_DISABLED
        );
        assertThat(disabled.canOverwriteFields()).isFalse();
        assertThat(disabled.nextMaintenanceOwner()).isEqualTo("LOCAL");

        PersonSyncDecision reclaimed = MaintenanceAuthorityGuard.resolvePersonSync(
            mdmPersonUnderLocalCare,
            MdmStatusSignal.EXPLICIT_ENABLED
        );
        assertThat(reclaimed.canOverwriteFields()).isTrue();
        assertThat(reclaimed.nextMaintenanceOwner()).isEqualTo("MDM");
        assertThat(reclaimed.nextMdmEnabled()).isEqualTo(1);
    }

    @Test
    void localSourceRecordIsNeverOvertakenEvenByExplicitEnabledMdm() {
        MdmOrganization localOrg = org("LOCAL", "LOCAL", true);
        OrgSyncDecision orgDecision = MaintenanceAuthorityGuard.resolveOrgSync(localOrg, MdmStatusSignal.EXPLICIT_ENABLED);
        assertThat(orgDecision.canOverwriteFields()).isFalse();
        assertThat(orgDecision.nextMaintenanceOwner()).isEqualTo("LOCAL");

        MdmPerson localPerson = person("LOCAL", "LOCAL", 1, 1);
        PersonSyncDecision personDecision = MaintenanceAuthorityGuard.resolvePersonSync(localPerson, MdmStatusSignal.EXPLICIT_ENABLED);
        assertThat(personDecision.canOverwriteFields()).isFalse();
        assertThat(personDecision.nextMaintenanceOwner()).isEqualTo("LOCAL");
    }

    @Test
    void mdmDisableHandsOwnershipToLocalAndUnknownPreservesExistingStatus() {
        MdmPerson activeMdm = person("MDM", "MDM", 1, 1);

        PersonSyncDecision disable = MaintenanceAuthorityGuard.resolvePersonSync(activeMdm, MdmStatusSignal.EXPLICIT_DISABLED);
        assertThat(disable.canOverwriteFields()).isTrue();
        assertThat(disable.nextMaintenanceOwner()).isEqualTo("LOCAL");
        assertThat(disable.nextMdmEnabled()).isEqualTo(0);
        assertThat(disable.nextStatus()).isEqualTo(0);

        PersonSyncDecision unknown = MaintenanceAuthorityGuard.resolvePersonSync(activeMdm, MdmStatusSignal.MISSING_OR_UNKNOWN);
        assertThat(unknown.canOverwriteFields()).isTrue();
        assertThat(unknown.nextMaintenanceOwner()).isEqualTo("MDM");
        assertThat(unknown.nextMdmEnabled()).isEqualTo(1);
        assertThat(unknown.nextStatus()).isEqualTo(1);
    }

    @Test
    void localDeptPrefixHelperGeneratesAndNormalizesDtsPrefix() {
        assertThat(MaintenanceAuthorityGuard.applyLocalPrefixIfRequested("", "DTS-", false)).startsWith("DTS-");
        assertThat(MaintenanceAuthorityGuard.applyLocalPrefixIfRequested("TEMP01", "DTS-", true)).isEqualTo("DTS-TEMP01");
        assertThat(MaintenanceAuthorityGuard.applyLocalPrefixIfRequested("DTS-TEMP01", "DTS-", true)).isEqualTo("DTS-TEMP01");
        assertThat(MaintenanceAuthorityGuard.applyLocalPrefixIfRequested("LOCAL01", "DTS-", false)).isEqualTo("LOCAL01");
    }

    private static MdmOrganization org(String sourceType, String owner, boolean enabled) {
        return new MdmOrganization(1L, "D01", null, "", "部门", null, "9012", "", "部门", sourceType, owner, enabled, "1", null, null, null, null, T0, T0);
    }

    private static MdmPerson person(String sourceType, String owner, int mdmEnabled, int status) {
        return new MdmPerson(
            1L,
            "P001",
            "p001",
            "张三",
            "D01",
            "9012",
            "",
            null,
            "1",
            null,
            null,
            "GENERAL",
            "0",
            "",
            sourceType,
            owner,
            mdmEnabled,
            status,
            T0,
            T0
        );
    }
}
