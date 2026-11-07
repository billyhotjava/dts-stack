package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.SubjectDomainRepository;
import com.yuzhi.dts.platform.repository.modeling.SubjectDomainRepository.StoredSubjectDomain;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.catalog.ArchitectureDictionaryWriteGuard;
import com.yuzhi.dts.platform.service.modeling.SubjectDomainContract.CreateCommand;
import com.yuzhi.dts.platform.service.modeling.SubjectDomainContract.ExpectedVersion;
import com.yuzhi.dts.platform.service.modeling.SubjectDomainContract.Status;
import com.yuzhi.dts.platform.service.modeling.SubjectDomainContract.UpdateCommand;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class SubjectDomainApplicationServiceTest {
    private static final UUID MART = UUID.fromString("30000000-0000-0000-0000-000000000001");
    private static final UUID ID = UUID.fromString("40000000-0000-0000-0000-000000000001");
    private static final String CHECKSUM = "a".repeat(64);

    @Mock private SubjectDomainRepository repository;
    @Mock private AuditService auditService;
    @Mock private ArchitectureDictionaryWriteGuard writeGuard;
    private SubjectDomainApplicationService service;

    @BeforeEach
    void setUp() {
        service = new SubjectDomainApplicationService(repository, auditService, new ObjectMapper(), writeGuard);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void createsWithAnEmptyOptionalPurpose(String purpose) {
        when(repository.activeMartExists("default", MART)).thenReturn(true);
        when(repository.insert(eq("default"), eq("alice"), any(), any(), anyString())).thenReturn(1);
        CreateCommand command = new CreateCommand("QA_DOMAIN", "QA domain", purpose, MART, "create-qa");

        var result = service.create("default", "alice", command);

        assertThat(result.replayed()).isFalse();
        assertThat(result.subjectDomain().purpose()).isNull();
        assertThat(result.subjectDomain().checksum()).matches("[0-9a-f]{64}");
        verify(repository).insert(eq("default"), eq("alice"), eq(command), eq(result.subjectDomain()), anyString());
        verify(writeGuard).requireWriteAccess();
    }

    @Test
    void clearsAnExistingPurposeWhileRetainingOptimisticVersionChecks() {
        when(repository.activeMartExists("default", MART)).thenReturn(true);
        when(repository.find("default", ID)).thenReturn(Optional.of(stored("Existing purpose")));
        when(repository.compareAndSet(eq("default"), eq("alice"), any(), any())).thenReturn(1);
        ExpectedVersion expected = new ExpectedVersion(ID, 1, CHECKSUM);

        var updated = service.update("default", "alice", ID, expected, new UpdateCommand("QA domain", " ", MART));

        assertThat(updated.purpose()).isNull();
        assertThat(updated.revision()).isEqualTo(2);
        assertThat(updated.checksum()).matches("[0-9a-f]{64}").isNotEqualTo(CHECKSUM);
        verify(repository).compareAndSet("default", "alice", expected, updated);
    }

    @ParameterizedTest
    @EnumSource(value = Status.class, names = {"CURRENT", "RETIRED"})
    void transitionsASubjectDomainWhosePurposeIsEmpty(Status target) {
        when(repository.find("default", ID)).thenReturn(Optional.of(stored(null)));
        when(repository.compareAndSet(eq("default"), eq("alice"), any(), any())).thenReturn(1);
        ExpectedVersion expected = new ExpectedVersion(ID, 1, CHECKSUM);

        var result = target == Status.CURRENT
            ? service.confirm("default", "alice", ID, expected)
            : service.retire("default", "alice", ID, expected);

        assertThat(result.purpose()).isNull();
        assertThat(result.status()).isEqualTo(target);
        assertThat(result.revision()).isEqualTo(2);
        assertThat(result.checksum()).matches("[0-9a-f]{64}");
        verify(repository).compareAndSet("default", "alice", expected, result);
    }

    @Test
    void clearingPurposeDoesNotAllowAStaleUpdate() {
        when(repository.activeMartExists("default", MART)).thenReturn(true);
        when(repository.find("default", ID)).thenReturn(Optional.of(stored("Existing purpose")));

        assertThatThrownBy(() -> service.update("default", "alice", ID,
            new ExpectedVersion(ID, 2, CHECKSUM), new UpdateCommand("QA domain", null, MART)))
            .isInstanceOf(ModelSpecException.class)
            .hasMessageContaining("changed");
        verify(repository, never()).compareAndSet(anyString(), anyString(), any(), any());
    }

    @Test
    void preservesTheChecksumOfANonemptyPurpose() {
        when(repository.activeMartExists("default", MART)).thenReturn(true);
        when(repository.insert(eq("default"), eq("alice"), any(), any(), anyString())).thenReturn(1);

        var result = service.create("default", "alice",
            new CreateCommand("QA_DOMAIN", "QA domain", "Existing purpose", MART, "create-qa"));

        assertThat(result.subjectDomain().checksum()).isEqualTo("eca8ae443fb2c12707ef15849543722c95ac600659b124f31da8f2a780451bab");
    }

    private StoredSubjectDomain stored(String purpose) {
        Instant now = Instant.parse("2026-11-07T00:00:00Z");
        return new StoredSubjectDomain(ID, "QA_DOMAIN", "QA domain", purpose, MART, Status.DRAFT,
            1, CHECKSUM, "create-qa", "request-hash", now, now);
    }
}
