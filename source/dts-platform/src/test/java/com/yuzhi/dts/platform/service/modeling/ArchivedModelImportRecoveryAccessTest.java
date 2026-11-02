package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ImplementationMode;
import java.sql.ResultSet;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;

/** Exercises candidate commands with the real object policy, including cancellation receipt replay. */
class ArchivedModelImportRecoveryAccessTest {
    private static final String TENANT = "tenant", ACTOR = "owner";
    private static final UUID MODEL = UUID.randomUUID(), PLAN = UUID.randomUUID(), DOMAIN = UUID.randomUUID(), CANDIDATE = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-10-18T09:00:00Z");
    private ModelSpecAccessService access;
    private ModelingIdentityService identities;
    private ModelReleaseCandidateService commands;
    private ModelReleaseCandidateRepository repository;
    private AdminDirectoryGateway directory;
    private ResultSet row;

    @BeforeEach
    @SuppressWarnings({"unchecked", "rawtypes"})
    void prepare() throws Exception {
        var jdbc = mock(JdbcTemplate.class);
        row = mock(ResultSet.class);
        when(row.getObject(1, UUID.class)).thenReturn(MODEL);
        when(row.getObject(2, UUID.class)).thenReturn(PLAN);
        when(row.getObject(3, UUID.class)).thenReturn(DOMAIN);
        when(row.getString(4)).thenReturn("APPLICATION");
        when(row.getString(5)).thenReturn("ARCHIVED");
        when(row.getString(6)).thenReturn(ACTOR);
        when(row.getString(7)).thenReturn(ACTOR);
        when(row.getString(8)).thenReturn("dept-a");
        when(row.getString(9)).thenReturn("DRAFT");
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class)))
            .thenAnswer(call -> List.of(((RowMapper) call.getArgument(1)).mapRow(row, 0)));
        directory = mock(AdminDirectoryGateway.class);
        when(directory.currentModelingUser(ACTOR)).thenReturn(user(ACTOR, "dept-a", AuthoritiesConstants.DEPT_DATA_OWNER));
        var domains = mock(ModelSpecDomainReadAccessPort.class);
        when(domains.visibleDomainIds()).thenReturn(Set.of(DOMAIN));
        access = new ModelSpecAccessService(jdbc, directory, domains, mock(ModelingPermissionAudit.class), TENANT);
        identities = new ModelingIdentityService(directory);
        repository = mock(ModelReleaseCandidateRepository.class);
        commands = new ModelReleaseCandidateService(repository, new ObjectMapper().findAndRegisterModules(),
            Clock.fixed(NOW, ZoneOffset.UTC), UUID::randomUUID, null,
            mock(ModelReleaseCandidateRetryDriftGate.class), mock(AuditService.class));
        ReflectionTestUtils.setField(commands, "modelAccess", new ModelSpecPlanWriteAccessAdapter(access));
    }

    @Test
    void ownerCanCancelAndReplayFailedCandidateAfterItsModelsWereArchived() {
        var current = candidate(DeliveryStatus.BUILD_FAILED);
        when(repository.find(TENANT, CANDIDATE)).thenReturn(Optional.of(current));
        var receipt = new AtomicReference<CommandEventView>();
        when(repository.findCommandByIdempotencyKey(TENANT, "recover-cancel"))
            .thenAnswer(call -> Optional.ofNullable(receipt.get()));
        when(repository.transitionAndAppend(any(), anyInt(), any(), any(), anyString(), any(), any()))
            .thenAnswer(call -> { receipt.set(call.getArgument(6)); return 1; });
        var command = new TransitionCommand(3, DeliveryStatus.CANCELLED, "recover-cancel", "reimport deleted models");
        identities.asCurrentUser(ACTOR, () -> {
            var first = commands.transition(TENANT, ACTOR, CANDIDATE, command);
            assertThat(first.candidate().status()).isEqualTo(DeliveryStatus.CANCELLED);
            assertThat(first.replayed()).isFalse();
            var replay = commands.transition(TENANT, ACTOR, CANDIDATE, command);
            assertThat(replay.replayed()).isTrue();
            assertThat(replay.candidate()).isEqualTo(first.candidate());
            assertThat(access.canEdit(TENANT, MODEL, ACTOR)).isFalse();
            assertThatThrownBy(() -> access.requireEdit(TENANT, MODEL, ACTOR)).isInstanceOf(ModelSpecException.class);
            return null;
        });
        verify(repository, times(1)).transitionAndAppend(any(), anyInt(), eq(DeliveryStatus.CANCELLED), any(), eq(ACTOR), any(), any());
    }

    @Test
    void archivedModelsStillCannotStartBuilds() {
        when(repository.find(TENANT, CANDIDATE)).thenReturn(Optional.of(candidate(DeliveryStatus.DRAFT)));
        assertThatThrownBy(() -> identities.asCurrentUser(ACTOR, () -> commands.transition(TENANT, ACTOR, CANDIDATE,
            new TransitionCommand(3, DeliveryStatus.BUILDING, "build-archived", "must remain blocked"))))
            .isInstanceOf(ModelSpecException.class);
        verify(repository, never()).transitionAndAppend(any(), anyInt(), any(), any(), anyString(), any(), any());
    }

    @Test
    void cleanupDoesNotAuthorizeAnotherAdsOwnerWithoutAnActiveGrant() throws Exception {
        when(row.getString(6)).thenReturn("another-owner");
        assertCleanupDenied(TENANT, ACTOR);
    }

    @Test
    void cleanupStillRequiresTheCurrentActor() {
        assertCleanupDenied(TENANT, "spoofed-actor");
    }

    @Test
    void cleanupStillRequiresTheServerTenant() {
        assertCleanupDenied("other-tenant", ACTOR);
    }

    @Test
    void cleanupStillRequiresDepartmentVisibility() throws Exception {
        when(row.getString(8)).thenReturn("dept-b");
        assertCleanupDenied(TENANT, ACTOR);
    }

    @Test
    void cleanupStillRejectsPublishedPlans() throws Exception {
        when(row.getString(9)).thenReturn("PUBLISHED");
        assertCleanupDenied(TENANT, ACTOR);
    }

    @Test
    void cleanupStillRejectsArchivedPlans() throws Exception {
        when(row.getString(9)).thenReturn("ARCHIVED");
        assertCleanupDenied(TENANT, ACTOR);
    }

    @Test
    void anActiveAdsGrantPermitsCleanupButDoesNotPermitArchivedEditing() throws Exception {
        when(row.getString(6)).thenReturn("another-owner");
        when(row.getBoolean(10)).thenReturn(true);
        identities.asCurrentUser(ACTOR, () -> {
            access.requireRetirement(TENANT, List.of(MODEL), ACTOR);
            assertThat(access.canEdit(TENANT, MODEL, ACTOR)).isFalse();
            return null;
        });
        when(row.getBoolean(10)).thenReturn(false);
        assertCleanupDenied(TENANT, ACTOR);
    }

    @Test
    void cleanupRejectsPartiallyVisibleOrEmptyScopes() {
        identities.asCurrentUser(ACTOR, () -> {
            assertThatThrownBy(() -> access.requireRetirement(TENANT, List.of(MODEL, UUID.randomUUID()), ACTOR))
                .isInstanceOf(ModelSpecException.class);
            assertThatThrownBy(() -> access.requireRetirement(TENANT, List.of(), ACTOR))
                .isInstanceOf(ModelSpecException.class);
            return null;
        });
    }

    @Test
    void readOnlyRecoveryProbeMatchesCleanupWithoutReopeningArchivedEditing() {
        identities.asCurrentUser(ACTOR, () -> {
            assertThat(access.canRetire(TENANT, List.of(MODEL), ACTOR)).isTrue();
            access.requireRetirement(TENANT, List.of(MODEL), ACTOR);
            assertThat(access.canEdit(TENANT, MODEL, ACTOR)).isFalse();
            assertThat(access.canRetire(TENANT, List.of(), ACTOR)).isFalse();
            assertThat(access.canRetire(TENANT, List.of(MODEL, UUID.randomUUID()), ACTOR)).isFalse();
            assertThat(access.canRetire(TENANT, List.of(MODEL), "spoofed")).isFalse();
            assertThat(access.canRetire("other-tenant", List.of(MODEL), ACTOR)).isFalse();
            return null;
        });
    }

    @Test
    void readOnlyRecoveryProbeRejectsForeignOwnershipDepartmentAndClosedPlans() throws Exception {
        when(row.getString(6)).thenReturn("another-owner");
        assertThat(identities.asCurrentUser(ACTOR, () -> access.canRetire(TENANT, List.of(MODEL), ACTOR))).isFalse();
        when(row.getString(6)).thenReturn(ACTOR);
        when(row.getString(8)).thenReturn("dept-b");
        assertThat(identities.asCurrentUser(ACTOR, () -> access.canRetire(TENANT, List.of(MODEL), ACTOR))).isFalse();
        when(row.getString(8)).thenReturn("dept-a");
        when(row.getString(9)).thenReturn("PUBLISHED");
        assertThat(identities.asCurrentUser(ACTOR, () -> access.canRetire(TENANT, List.of(MODEL), ACTOR))).isFalse();
        when(row.getString(9)).thenReturn("ARCHIVED");
        assertThat(identities.asCurrentUser(ACTOR, () -> access.canRetire(TENANT, List.of(MODEL), ACTOR))).isFalse();
    }

    private void assertCleanupDenied(String tenant, String actor) {
        assertThatThrownBy(() -> identities.asCurrentUser(ACTOR, () -> {
            access.requireRetirement(tenant, List.of(MODEL), actor);
            return null;
        })).isInstanceOf(ModelSpecException.class);
    }

    private static ModelingUser user(String id, String dept, String role) {
        return new ModelingUser(id, id, id, dept, dept, List.of(role), true, "GENERAL");
    }

    private static CandidateView candidate(DeliveryStatus status) {
        var entry = new EntryView(UUID.randomUUID(), TENANT, CANDIDATE, PLAN, MODEL, 1, "a".repeat(64),
            null, ImplementationMode.DBT_MANAGED, status, 0, "imported");
        return new CandidateView(CANDIDATE, TENANT, PLAN, "dev", status, 3, "create", "f".repeat(64),
            new DeliveryAuditView(ACTOR, NOW, null, null, null, null, null, null), ACTOR, NOW, List.of(entry));
    }
}
