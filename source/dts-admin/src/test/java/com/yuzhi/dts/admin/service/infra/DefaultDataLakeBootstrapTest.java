package com.yuzhi.dts.admin.service.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.domain.InfraDataSource;
import com.yuzhi.dts.admin.repository.InfraDataSourceRepository;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class DefaultDataLakeBootstrapTest {

    @Mock
    private InfraDataSourceRepository repository;

    @Mock
    private InfraAdminService infraAdminService;

    private DefaultDataLakeBootstrap bootstrap(InfraSecretService secretService, String password) {
        return new DefaultDataLakeBootstrap(
            repository,
            secretService,
            infraAdminService,
            new ObjectMapper(),
            true,
            "jdbc:postgresql://dts-pg:5432/biadmin",
            "biadmin",
            password,
            "postgresqlwriter"
        );
    }

    @Test
    void freshSeededDefaultLake_getsEncryptedCredentialsAndWriterTemplate() {
        InfraSecretService secretService = AdminInfraSecretServiceTest.service(AdminInfraSecretServiceTest.TEST_KEY, false);
        InfraDataSource seeded = seededLake();
        when(repository.findAll()).thenReturn(List.of(seeded));

        DefaultDataLakeBootstrap.Result result = bootstrap(secretService, "BiPwd#2026").reconcile();

        assertThat(result.defaultLakesPatched()).isEqualTo(1);
        verify(repository).save(seeded);
        Map<String, Object> secrets = secretService.readSecrets(seeded);
        assertThat(secrets).containsEntry("password", "BiPwd#2026");
        @SuppressWarnings("unchecked")
        Map<String, Object> template = (Map<String, Object>) secrets.get("destinationConfig");
        assertThat(template).containsEntry("password", DataLakeSecretPolicy.PASSWORD_PLACEHOLDER);
        assertThat(template).containsEntry("username", "biadmin");
        assertThat(template.toString()).doesNotContain("BiPwd#2026").contains("jdbc:postgresql://dts-pg:5432/biadmin");
        assertThat(seeded.getProps()).containsEntry("destinationDefinitionId", "postgresqlwriter");
        assertThat(seeded.isHasSecrets()).isTrue();
        assertThat(seeded.getSecureKeyVersion()).isEqualTo("v1");
        assertThat(new String(seeded.getSecureProps(), StandardCharsets.UTF_8)).doesNotContain("BiPwd#2026");
        assertThat(seeded.getHeartbeatStatus()).isEqualTo("UNKNOWN");
    }

    @Test
    void adminConfiguredValuesAreNotOverwritten() {
        InfraSecretService secretService = AdminInfraSecretServiceTest.service(AdminInfraSecretServiceTest.TEST_KEY, false);
        InfraDataSource seeded = seededLake();
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("destinationDefinitionId", "rdbmswriter");
        seeded.setProps(props);
        Map<String, Object> customTemplate = new LinkedHashMap<>();
        customTemplate.put("password", DataLakeSecretPolicy.PASSWORD_PLACEHOLDER);
        customTemplate.put("writeMode", "update");
        secretService.applySecrets(seeded, Map.of("password", "admin-chosen", "destinationConfig", customTemplate));
        when(repository.findAll()).thenReturn(List.of(seeded));

        DefaultDataLakeBootstrap.Result result = bootstrap(secretService, "from-env").reconcile();

        assertThat(result.defaultLakesPatched()).isZero();
        verify(repository, never()).save(any());
        assertThat(secretService.readSecrets(seeded)).containsEntry("password", "admin-chosen");
    }

    @Test
    void legacyPlaintextRowIsMigrated() {
        InfraSecretService legacy = AdminInfraSecretServiceTest.service(null, true);
        InfraDataSource row = new InfraDataSource();
        row.setId(UUID.randomUUID());
        row.setName("报表库");
        row.setType("JDBC");
        row.setJdbcUrl("jdbc:postgresql://report:5432/report");
        row.setUsername("report");
        Map<String, Object> template = new LinkedHashMap<>();
        template.put("username", "report");
        template.put("password", "plain-in-template");
        legacy.applySecrets(row, Map.of("destinationConfig", template));
        when(repository.findAll()).thenReturn(List.of(row));

        InfraSecretService current = AdminInfraSecretServiceTest.service(AdminInfraSecretServiceTest.TEST_KEY, false);
        DefaultDataLakeBootstrap.Result result = bootstrap(current, "from-env").reconcile();

        assertThat(result.templatesSanitized()).isEqualTo(1);
        assertThat(result.reEncrypted()).isEqualTo(1);
        assertThat(current.isStoredInPlaintext(row)).isFalse();
        Map<String, Object> secrets = current.readSecrets(row);
        assertThat(secrets).containsEntry("password", "plain-in-template");
        assertThat(secrets.get("destinationConfig").toString()).doesNotContain("plain-in-template");
    }

    @Test
    void missingEncryptionKey_doesNotPersistPlaintext() {
        InfraSecretService secretService = AdminInfraSecretServiceTest.service(null, false);
        InfraDataSource seeded = seededLake();
        when(repository.findAll()).thenReturn(List.of(seeded));

        DefaultDataLakeBootstrap.Result result = bootstrap(secretService, "BiPwd#2026").reconcile();

        assertThat(result.defaultLakesPatched()).isZero();
        assertThat(result.errors()).hasSize(1);
        verify(repository, never()).save(any());
        assertThat(seeded.getSecureProps()).isNull();
    }

    private InfraDataSource seededLake() {
        InfraDataSource seeded = new InfraDataSource();
        seeded.setId(UUID.randomUUID());
        seeded.setName("数仓 (biadmin)");
        seeded.setType("postgres");
        seeded.setJdbcUrl("jdbc:postgresql://dts-pg:5432/biadmin");
        seeded.setUsername("biadmin");
        seeded.setDescription("系统默认数据湖，自动创建");
        seeded.setStatus("ACTIVE");
        seeded.setDefaulted(true);
        seeded.setHeartbeatStatus("UP");
        return seeded;
    }
}
