package com.yuzhi.dts.platform.service.modeling.imports.apply;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.service.audit.AuditService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** The identity move against PostgreSQL with the active-identity unique index (opt-in, see the preview job DB test). */
@EnabledIfSystemProperty(named = "jobs.db.url", matches = ".+")
class ModelImportIdentityReassociationDbTest {

    @Test
    void movesTheActiveIdentityOnceAuditsItAndNeverTakesAnOwnedId() {
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
            System.getProperty("jobs.db.url"), System.getProperty("jobs.db.user", "postgres"), System.getProperty("jobs.db.password", "")
        ));
        jdbc.execute("DROP TABLE IF EXISTS modeling_model_implementation");
        jdbc.execute("CREATE TABLE modeling_model_implementation (id uuid PRIMARY KEY, tenant_id varchar(128), project_key varchar(256), dbt_unique_id varchar(512), model_spec_id uuid, import_reset_id uuid)");
        jdbc.execute("CREATE UNIQUE INDEX uk_modeling_model_implementation_dbt ON modeling_model_implementation (tenant_id, project_key, dbt_unique_id) WHERE import_reset_id IS NULL");
        UUID model = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        jdbc.update("INSERT INTO modeling_model_implementation VALUES (?, 't', 'pjm', 'model.pjm.old', ?, null)", UUID.randomUUID(), model);
        jdbc.update("INSERT INTO modeling_model_implementation VALUES (?, 't', 'pjm', 'model.pjm.taken', ?, null)", UUID.randomUUID(), other);
        AuditService audit = mock(AuditService.class);
        var identities = new ModelImportIdentityReassociation(jdbc, audit);

        identities.reassociate("t", "alice", "pjm", "model.pjm.old", "model.pjm.new", model, UUID.randomUUID());
        identities.reassociate("t", "alice", "pjm", "model.pjm.old", "model.pjm.new", model, UUID.randomUUID());

        assertThat(jdbc.queryForObject("select dbt_unique_id from modeling_model_implementation where model_spec_id = ?", String.class, model))
            .isEqualTo("model.pjm.new");
        verify(audit, times(1)).auditAction(eq(ModelImportIdentityReassociation.RENAME_ACTION), eq(AuditStage.SUCCESS), eq(model.toString()), any());
        assertThatThrownBy(() -> identities.reassociate("t", "alice", "pjm", "model.pjm.gone", "model.pjm.x", UUID.randomUUID(), UUID.randomUUID()))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> identities.reassociate("t", "alice", "pjm", "model.pjm.new", "model.pjm.taken", model, UUID.randomUUID()))
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(ModelImportIdentityReassociation.renamedFrom("{\"renameSourceUniqueId\":\"model.pjm.old\"}")).isEqualTo("model.pjm.old");
        assertThat(ModelImportIdentityReassociation.renamedFrom("{}")).isNull();
    }
}
