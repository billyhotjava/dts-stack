package com.yuzhi.dts.platform.service.permission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.domain.permission.AssetGrant;
import com.yuzhi.dts.platform.domain.visualization.BiReportLink;
import com.yuzhi.dts.platform.repository.permission.AssetGrantRepository;
import com.yuzhi.dts.platform.repository.permission.AssetOwnershipRepository;
import com.yuzhi.dts.platform.repository.visualization.BiReportLinkRepository;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;

@ExtendWith(MockitoExtension.class)
class ScreenSharingContractTest {
    @Mock AssetGrantRepository grants;
    @Mock AssetOwnershipRepository ownership;
    @Mock BiReportLinkRepository links;

    @ParameterizedTest
    @ValueSource(strings = { "PUBLIC", "INTERNAL", "SECRET", "CONFIDENTIAL" })
    void unsharedScreenIsHiddenFromOtherUsersRegardlessOfClassification(String classification) {
        DashboardAccessGuard guard = new DashboardAccessGuard(grants);
        BiReportLink screen = screen(classification);
        var employee = DashboardAccessGuard.Caller.of("bob", Set.of("PUBLIC", "INTERNAL", "SECRET", "CONFIDENTIAL"), Set.of("ROLE_EMPLOYEE"), "D01");
        var leader = new DashboardAccessGuard.Caller("leader", Set.of("PUBLIC", "INTERNAL", "SECRET", "CONFIDENTIAL"), Set.of("ROLE_INST_LEADER"), "D01", true, true);
        assertThat(guard.canView(screen, employee).allow()).isFalse();
        assertThat(guard.canView(screen, leader).allow()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = { "PUBLIC", "INTERNAL", "SECRET", "CONFIDENTIAL" })
    void openingUnsharedScreenIsDeniedRegardlessOfClassification(String classification) {
        AssetPermissionService service = new AssetPermissionService(ownership, grants);
        assertThat(service.check("bob", List.of("ROLE_EMPLOYEE"), "D01", "SCREEN", "7", "CONFIDENTIAL", classification).allowed()).isFalse();
    }

    @Test
    void publicClassificationDoesNotAddUnsharedScreensToAccessibleIds() {
        lenient().when(links.findEnabledScreensForPermission()).thenReturn(List.of(screen("PUBLIC")));
        AssetPermissionService service = new AssetPermissionService(ownership, grants, links);
        var result = service.listAccessibleAssetIds("bob", List.of("ROLE_EMPLOYEE"), "D01", "SCREEN", PageRequest.of(0, 100), "CONFIDENTIAL");
        assertThat(result.assetIds()).isEmpty();
    }

    @Test
    void revokingTheOnlyShareHidesEvenAPublicScreen() {
        AssetGrant share = new AssetGrant();
        share.setPermission("READ");
        when(grants.findActiveGrantsForUser(eq("SCREEN"), eq("7"), eq("bob"), anyList(), eq("D01"), any(Instant.class)))
            .thenReturn(List.of(share), List.of());
        DashboardAccessGuard guard = new DashboardAccessGuard(grants);
        var bob = DashboardAccessGuard.Caller.of("bob", Set.of("PUBLIC"), Set.of("ROLE_EMPLOYEE"), "D01");
        assertThat(guard.canView(screen("PUBLIC"), bob).allow()).isTrue();
        assertThat(guard.canView(screen("PUBLIC"), bob).allow()).isFalse();
    }

    @Test
    void creatorAndSystemAdministratorsKeepAccessWithoutSharing() {
        DashboardAccessGuard guard = new DashboardAccessGuard(grants);
        assertThat(guard.canView(screen("PUBLIC"), DashboardAccessGuard.Caller.of("alice", Set.of(), Set.of(), null)).allow()).isTrue();
        for (String role : List.of("ROLE_ADMIN", "ROLE_OP_ADMIN")) {
            var admin = new DashboardAccessGuard.Caller("admin", Set.of(), Set.of(role), null, true, true);
            assertThat(guard.canView(screen("PUBLIC"), admin).allow()).isTrue();
            assertThat(new AssetPermissionService(ownership, grants).check("admin", List.of(role), null, "SCREEN", "7").allowed()).isTrue();
        }
    }

    private BiReportLink screen(String classification) {
        BiReportLink link = new BiReportLink();
        link.setCode("screen-7");
        link.setReportType("SCREEN");
        link.setClassification(classification);
        link.setCreatedBy("alice");
        link.setEnabled(true);
        return link;
    }
}
