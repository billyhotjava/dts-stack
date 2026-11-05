package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** S10DC-237: binding a model table to an ingestion task follows role and department only, never model editing rights. */
class ModelSpecAccessIngestionBindingTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ModelSpecAccessService access = new ModelSpecAccessService(jdbc, mock(AdminDirectoryGateway.class),
        mock(ModelSpecDomainReadAccessPort.class), mock(ModelingPermissionAudit.class), "tenant");
    private final ModelingIdentityService identities = new ModelingIdentityService(mock(AdminDirectoryGateway.class));

    private final UUID ownDraft = UUID.randomUUID();
    private final UUID ownInPublishedPlan = UUID.randomUUID();
    private final UUID ownArchived = UUID.randomUUID();
    private final UUID otherDepartment = UUID.randomUUID();

    private record Stored(UUID id, String status, String department, String planStatus) {}

    ModelSpecAccessIngestionBindingTest() throws Exception {
        List<Stored> stored = List.of(
            new Stored(ownDraft, "DRAFT", "D1", "DRAFT"),
            new Stored(ownInPublishedPlan, "PUBLISHED", "D1", "PUBLISHED"),
            new Stored(ownArchived, "ARCHIVED", "D1", "DRAFT"),
            new Stored(otherDepartment, "PUBLISHED", "D2", "DRAFT"));
        when(jdbc.query(contains("from modeling_model_spec s join modeling_warehouse_plan p"), any(RowMapper.class), any(Object[].class)))
            .thenAnswer(invocation -> {
                RowMapper<?> mapper = invocation.getArgument(1);
                List<Object> rows = new ArrayList<>();
                for (Stored row : stored) {
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getObject(1, UUID.class)).thenReturn(row.id());
                    when(rs.getObject(2, UUID.class)).thenReturn(UUID.randomUUID());
                    when(rs.getObject(3, UUID.class)).thenReturn(UUID.randomUUID());
                    when(rs.getString(4)).thenReturn("SOURCE");
                    when(rs.getString(5)).thenReturn(row.status());
                    when(rs.getString(8)).thenReturn(row.department());
                    when(rs.getString(9)).thenReturn(row.planStatus());
                    rows.add(mapper.mapRow(rs, rows.size()));
                }
                return rows;
            });
    }

    private Set<UUID> bindable(ModelingUser user) {
        return identities.withIdentity(user, () ->
            access.ingestionBindable("tenant", List.of(ownDraft, ownInPublishedPlan, ownArchived, otherDepartment), user.id()));
    }

    private static ModelingUser user(String department, String... roles) {
        return new ModelingUser("u-" + department, "user", "用户", department, department, List.of(roles), true, null);
    }

    @Test
    void aDepartmentMaintainerReachesItsOwnDepartmentWhateverThePlanStageOrEditLock() {
        assertThat(bindable(user("D1", "ROLE_DEPT_DATA_OWNER"))).containsExactlyInAnyOrder(ownDraft, ownInPublishedPlan, ownArchived);
    }

    @Test
    void anInstituteRoleReachesEveryDepartment() {
        assertThat(bindable(user("D9", "ROLE_INST_DATA_OWNER")))
            .containsExactlyInAnyOrder(ownDraft, ownInPublishedPlan, ownArchived, otherDepartment);
    }

    @Test
    void anAccountWithoutADataMaintainerRoleReachesNothing() {
        assertThat(bindable(user("D1", "ROLE_USER"))).isEmpty();
        verifyNoInteractions(jdbc);
    }

    @Test
    void anotherActorThanTheCurrentUserReachesNothing() {
        var current = user("D1", "ROLE_DEPT_DATA_OWNER");
        assertThat(identities.withIdentity(current, () -> access.ingestionBindable("tenant", List.of(ownDraft), "someone-else"))).isEmpty();
        assertThat(identities.withIdentity(current, () -> access.ingestionBindable("other-tenant", List.of(ownDraft), current.id()))).isEmpty();
    }
}
