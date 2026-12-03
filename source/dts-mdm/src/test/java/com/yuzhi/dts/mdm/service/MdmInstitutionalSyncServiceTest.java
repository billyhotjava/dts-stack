package com.yuzhi.dts.mdm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.mdm.domain.MdmChangeLogEntry;
import com.yuzhi.dts.mdm.domain.MdmOrganization;
import com.yuzhi.dts.mdm.repository.MdmChangeLogRepository;
import com.yuzhi.dts.mdm.repository.MdmOrganizationRepository;
import com.yuzhi.dts.mdm.repository.MdmPersonImportDetailRepository;
import com.yuzhi.dts.mdm.repository.MdmPersonRepository;
import com.yuzhi.dts.mdm.service.MdmInstitutionalSyncService.MdmOrgSyncItem;
import com.yuzhi.dts.mdm.service.MdmInstitutionalSyncService.MdmSyncRequest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class MdmInstitutionalSyncServiceTest {

    @Test
    void publishesAncestorsBeforeChildrenInAnUnorderedInstitutionalBatch() {
        MdmOrganizationRepository organizations = mock(MdmOrganizationRepository.class);
        MdmChangeLogRepository changes = mock(MdmChangeLogRepository.class);
        Map<String, MdmOrganization> saved = new HashMap<>();
        when(organizations.findByDeptCodeIgnoreCase(anyString())).thenAnswer(
            call -> Optional.ofNullable(saved.get(call.getArgument(0, String.class).toUpperCase(Locale.ROOT)))
        );
        when(organizations.insert(any(MdmOrganization.class))).thenAnswer(call -> {
            MdmOrganization organization = call.getArgument(0);
            saved.put(organization.deptCode().toUpperCase(Locale.ROOT), organization);
            return organization;
        });
        Instant now = Instant.parse("2026-12-03T08:00:00Z");
        MdmInstitutionalSyncService service = new MdmInstitutionalSyncService(
            organizations,
            mock(MdmPersonRepository.class),
            mock(MdmPersonImportDetailRepository.class),
            changes,
            Clock.fixed(now, ZoneOffset.UTC)
        );

        var report = service.syncBatch(new MdmSyncRequest(
            "institution",
            List.of(department("Research", " north "), department("North", "HQ"), department("HQ", null)),
            List.of()
        ));

        assertThat(report.orgsApplied()).isEqualTo(3);
        assertThat(report.orgsInvalid()).isZero();
        InOrder feed = inOrder(changes);
        feed.verify(changes).append(eq(MdmChangeLogEntry.ENTITY_DEPT), eq("HQ"), eq(MdmChangeLogEntry.CHANGE_UPSERT), any(), eq(now));
        feed.verify(changes).append(
            eq(MdmChangeLogEntry.ENTITY_DEPT), eq("North"), eq(MdmChangeLogEntry.CHANGE_UPSERT),
            argThat(state -> "HQ".equals(state.get("parentDeptCode"))), eq(now)
        );
        feed.verify(changes).append(
            eq(MdmChangeLogEntry.ENTITY_DEPT), eq("Research"), eq(MdmChangeLogEntry.CHANGE_UPSERT),
            argThat(state -> "North".equals(state.get("parentDeptCode"))), eq(now)
        );
    }

    private static MdmOrgSyncItem department(String code, String parent) {
        return new MdmOrgSyncItem(code, parent, code, null, null, null, null, 1, null);
    }
}
