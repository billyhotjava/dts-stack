package com.yuzhi.dts.mdm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.mdm.domain.MaintenanceAuthorityGuard;
import com.yuzhi.dts.mdm.domain.MdmChangeLogEntry;
import com.yuzhi.dts.mdm.domain.MdmOrganization;
import com.yuzhi.dts.mdm.domain.MdmPerson;
import com.yuzhi.dts.mdm.repository.MdmChangeLogRepository;
import com.yuzhi.dts.mdm.repository.MdmOrganizationRepository;
import com.yuzhi.dts.mdm.repository.MdmPersonRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MdmPersonServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-02T08:00:00Z");

    private MdmPersonRepository personRepository;
    private MdmOrganizationRepository organizationRepository;
    private MdmChangeLogRepository changeLogRepository;
    private MdmPersonService service;

    @BeforeEach
    void setUp() {
        personRepository = mock(MdmPersonRepository.class);
        organizationRepository = mock(MdmOrganizationRepository.class);
        changeLogRepository = mock(MdmChangeLogRepository.class);
        service = new MdmPersonService(
            personRepository,
            organizationRepository,
            changeLogRepository,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void updatesLocalPersonDepartmentByAccountFallbackAndAppendsChangeLog() {
        MdmPerson existing = person(
            10L,
            "P001",
            "alice",
            "DTS-OLD",
            MaintenanceAuthorityGuard.SOURCE_LOCAL,
            MaintenanceAuthorityGuard.OWNER_LOCAL,
            1
        );
        when(personRepository.findByAccountIgnoreCase("alice")).thenReturn(Optional.of(existing));
        when(organizationRepository.findByDeptCodeIgnoreCase("dts-new")).thenReturn(Optional.of(org("DTS-NEW")));
        when(personRepository.update(any(MdmPerson.class))).thenAnswer(inv -> inv.getArgument(0));

        MdmPerson updated = service.updateDepartment(
            new MdmPersonService.UpdatePersonDepartmentRequest("alice", null, "dts-new")
        );

        assertThat(updated.deptCode()).isEqualTo("DTS-NEW");
        assertThat(updated.updatedAt()).isEqualTo(NOW);
        verify(personRepository).update(any(MdmPerson.class));
        verify(changeLogRepository).append(
            eq(MdmChangeLogEntry.ENTITY_PERSON),
            eq("P001"),
            eq(MdmChangeLogEntry.CHANGE_UPSERT),
            any(),
            eq(NOW)
        );
    }

    @Test
    void updatesMdmDisabledPersonHandedOffToLocalOwnerByPersonCode() {
        MdmPerson existing = person(
            11L,
            "P002",
            "bob",
            "901201",
            MaintenanceAuthorityGuard.SOURCE_MDM,
            MaintenanceAuthorityGuard.OWNER_LOCAL,
            0
        );
        when(personRepository.findByPersonCode("P002")).thenReturn(Optional.of(existing));
        when(organizationRepository.findByDeptCodeIgnoreCase("DTS-LAB01")).thenReturn(Optional.of(org("DTS-LAB01")));
        when(personRepository.update(any(MdmPerson.class))).thenAnswer(inv -> inv.getArgument(0));

        MdmPerson updated = service.updateDepartment(
            new MdmPersonService.UpdatePersonDepartmentRequest("bob", "P002", "DTS-LAB01")
        );

        assertThat(updated.deptCode()).isEqualTo("DTS-LAB01");
        verify(personRepository).update(any(MdmPerson.class));
    }

    @Test
    void rejectsDepartmentChangeForActiveMdmOwnedPersonWith409() {
        MdmPerson existing = person(
            12L,
            "P003",
            "carol",
            "901201",
            MaintenanceAuthorityGuard.SOURCE_MDM,
            MaintenanceAuthorityGuard.OWNER_MDM,
            1
        );
        when(personRepository.findByPersonCode("P003")).thenReturn(Optional.of(existing));
        when(organizationRepository.findByDeptCodeIgnoreCase("901202")).thenReturn(Optional.of(org("901202")));

        assertThatThrownBy(() ->
            service.updateDepartment(new MdmPersonService.UpdatePersonDepartmentRequest("carol", "P003", "901202"))
        )
            .isInstanceOf(MdmApiException.class)
            .satisfies(ex -> {
                MdmApiException apiEx = (MdmApiException) ex;
                assertThat(apiEx.httpStatus()).isEqualTo(409);
                assertThat(apiEx.code()).isEqualTo("PERSON_DEPT_MANAGED_BY_MDM");
            });

        verify(personRepository, never()).update(any(MdmPerson.class));
        verify(changeLogRepository, never()).append(any(), any(), any(), any(), any());
    }

    @Test
    void treatsSameDepartmentAsIdempotentNoOpEvenForMdmOwnedPerson() {
        MdmPerson existing = person(
            13L,
            "P004",
            "dave",
            "901201",
            MaintenanceAuthorityGuard.SOURCE_MDM,
            MaintenanceAuthorityGuard.OWNER_MDM,
            1
        );
        when(personRepository.findByPersonCode("P004")).thenReturn(Optional.of(existing));
        when(organizationRepository.findByDeptCodeIgnoreCase("901201")).thenReturn(Optional.of(org("901201")));

        MdmPerson result = service.updateDepartment(
            new MdmPersonService.UpdatePersonDepartmentRequest("dave", "P004", "901201")
        );

        assertThat(result).isSameAs(existing);
        verify(personRepository, never()).update(any(MdmPerson.class));
        verify(changeLogRepository, never()).append(any(), any(), any(), any(), any());
    }

    @Test
    void rejectsUnknownPersonWith404AndUnknownDeptWith400() {
        when(personRepository.findByAccountIgnoreCase("ghost")).thenReturn(Optional.empty());
        assertThatThrownBy(() ->
            service.updateDepartment(new MdmPersonService.UpdatePersonDepartmentRequest("ghost", null, "D01"))
        )
            .isInstanceOf(MdmApiException.class)
            .satisfies(ex -> assertThat(((MdmApiException) ex).httpStatus()).isEqualTo(404));

        MdmPerson existing = person(
            14L,
            "P005",
            "eve",
            "DTS-OLD",
            MaintenanceAuthorityGuard.SOURCE_LOCAL,
            MaintenanceAuthorityGuard.OWNER_LOCAL,
            1
        );
        when(personRepository.findByPersonCode("P005")).thenReturn(Optional.of(existing));
        when(organizationRepository.findByDeptCodeIgnoreCase("UNKNOWN")).thenReturn(Optional.empty());

        assertThatThrownBy(() ->
            service.updateDepartment(new MdmPersonService.UpdatePersonDepartmentRequest("eve", "P005", "UNKNOWN"))
        )
            .isInstanceOf(MdmApiException.class)
            .satisfies(ex -> assertThat(((MdmApiException) ex).httpStatus()).isEqualTo(400));
    }

    private static MdmPerson person(
        Long id,
        String personCode,
        String account,
        String deptCode,
        String sourceType,
        String owner,
        int mdmEnabled
    ) {
        return new MdmPerson(
            id,
            personCode,
            account,
            "测试人员",
            deptCode,
            "9012",
            null,
            null,
            null,
            null,
            null,
            "GENERAL",
            null,
            null,
            sourceType,
            owner,
            mdmEnabled,
            1,
            NOW.minusSeconds(60),
            NOW.minusSeconds(60)
        );
    }

    private static MdmOrganization org(String deptCode) {
        return new MdmOrganization(
            1L,
            deptCode,
            null,
            null,
            "测试部门",
            null,
            "9012",
            null,
            "1",
            MaintenanceAuthorityGuard.SOURCE_LOCAL,
            MaintenanceAuthorityGuard.OWNER_LOCAL,
            true,
            null,
            null,
            null,
            null,
            null,
            NOW.minusSeconds(60),
            NOW.minusSeconds(60)
        );
    }
}
