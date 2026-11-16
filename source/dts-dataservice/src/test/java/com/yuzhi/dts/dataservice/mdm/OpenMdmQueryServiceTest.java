package com.yuzhi.dts.dataservice.mdm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.dataservice.web.OpenApiError;
import com.yuzhi.dts.dataservice.web.OpenApiException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class OpenMdmQueryServiceTest {

    private final MdmSnapshotRepository repository = mock(MdmSnapshotRepository.class);
    private final OpenMdmQueryService service = new OpenMdmQueryService(repository);
    private final Instant asOf = Instant.parse("2026-11-16T02:00:00Z");

    @Test
    void parameterCombinationsArePassedThrough() {
        synced(MdmDataset.DEPTS);
        service.depts(null, null);
        verify(repository).findDepts(null, null);
        service.depts("1", null);
        verify(repository).findDepts("1", null);
        service.depts(null, "9012");
        verify(repository).findDepts(null, "9012");
        service.depts("0", "ORG_9012-a");
        verify(repository).findDepts("0", "ORG_9012-a");
    }

    @Test
    void invalidParametersAre400() {
        synced(MdmDataset.DEPTS);
        for (String status : List.of("2", "-1", "true", " 1")) {
            assertError(() -> service.depts(status, null), OpenApiError.PARAM_INVALID);
        }
        for (String org : List.of("90 12", "x".repeat(65), "9012';--", "部门")) {
            assertError(() -> service.depts(null, org), OpenApiError.PARAM_INVALID);
        }
    }

    @Test
    void neverSyncedSnapshotIs503() {
        when(repository.findState(MdmDataset.USERS)).thenReturn(Optional.empty());
        assertError(() -> service.users(null, null), OpenApiError.SERVICE_UNAVAILABLE);
        when(repository.findState(MdmDataset.USERS)).thenReturn(
            Optional.of(new SnapshotState("mdm.users", null, null, asOf, "HTTP_503", null, null))
        );
        assertError(() -> service.users(null, null), OpenApiError.SERVICE_UNAVAILABLE);
    }

    @Test
    void usersGetEmptyIdentityCardAndIntegerStatusFilter() {
        synced(MdmDataset.USERS);
        when(repository.findUsers(1, null)).thenReturn(
            List.of(new MdmUser("d", "u1", "张三", 1, "1", "0", "9012", "D1", "t", "t", ""))
        );
        OpenMdmQueryService.Result<MdmUserView> result = service.users("1", null);
        assertThat(result.asOf()).isEqualTo(asOf);
        assertThat(result.items()).singleElement().extracting(MdmUserView::identityCard).isEqualTo("");
    }

    private void synced(MdmDataset dataset) {
        when(repository.findState(dataset)).thenReturn(Optional.of(new SnapshotState(dataset.key(), asOf, asOf, asOf, null, 1, "x")));
    }

    private static void assertError(Runnable call, OpenApiError expected) {
        assertThatThrownBy(call::run).isInstanceOf(OpenApiException.class).extracting(e -> ((OpenApiException) e).error()).isEqualTo(expected);
    }
}
