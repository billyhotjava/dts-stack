package com.yuzhi.dts.admin.service.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.repository.audit.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

class PlatformAuditObservedCatalogPostgresTest extends AdminAuditQueryPostgresTest {
    @Test void observedActionsClassifyThroughTheRealCatalogAndPreserveResults() throws Exception {
        var context = (AnnotationConfigApplicationContext) ReflectionTestUtils.getField(AdminAuditQueryPostgresTest.class, "context");
        var jdbc = new JdbcTemplate(context.getBean(DataSource.class));
        jdbc.execute("CREATE UNIQUE INDEX IF NOT EXISTS observed_module_key ON audit_module_catalog(source_system,module_key)");
        jdbc.execute("CREATE UNIQUE INDEX IF NOT EXISTS observed_action_key ON audit_action_catalog(source_system,action_code)");
        jdbc.execute("CREATE TABLE IF NOT EXISTS audit_resource_dictionary(resource_key varchar(128) PRIMARY KEY,display_name varchar(128),category varchar(64),enabled boolean,order_value integer,updated_at timestamptz)");
        String xml;
        try (var input = getClass().getResourceAsStream("/config/liquibase/changelog/20261104_01_platform_http_audit_catalog.xml")) {
            assertThat(input).isNotNull();
            xml = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        String sql = xml.substring(xml.indexOf("<![CDATA[") + 9, xml.indexOf("]]>"));
        jdbc.execute(sql);
        jdbc.execute(sql);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_action_catalog WHERE source_system='platform' AND version='platform-audit-20261104'", Integer.class)).isEqualTo(84);
        var misses = mock(AuditClassificationMissRepository.class);
        var catalog = new AuditActionCatalogService(context.getBean(AuditActionCatalogRepository.class), misses);
        var mapper = new ObjectMapper();
        var audit = new AuditV2Service(new AuditRecorder(context.getBean(AuditEntryRepository.class), null, mapper),
            mock(AuditButtonRegistry.class), mock(ChangeSnapshotFormatter.class), mapper, catalog);
        List<String> contracts;
        try (var input = getClass().getResourceAsStream("/audit/platform-http-20261104.csv")) {
            assertThat(input).isNotNull();
            contracts = new String(input.readAllBytes(), StandardCharsets.UTF_8).lines().skip(1).toList();
        }
        for (String line : contracts) {
            String[] c = line.split("\\|", -1);
            for (AuditResultStatus result : AuditResultStatus.values()) {
                var builder = AuditActionRequest.builder("employee", c[2]).sourceSystem("platform")
                    .summary(c[3]).result(result).request(c[1], c[0]);
                if (!c[7].isEmpty()) builder.target(c[6], c[7], c[7]);
                var saved = audit.record(builder.build());
                assertThat(saved.getModuleKey()).isEqualTo(c[5]);
                assertThat(saved.getOperationName()).isEqualTo(c[3]);
                assertThat(saved.getOperationKind()).isEqualTo(c[4]);
                assertThat(saved.getResult()).isEqualTo(result.code());
                assertThat(saved.getMetadata()).doesNotContainKey("classificationReason");
            }
        }
        verifyNoInteractions(misses);
        assertThat(catalog.resolve("platform", "MODELING_DIMENSION_DEFINITION_RESTORE").orElseThrow().operationKind()).isEqualTo(AuditOperationKind.UPDATE);
        jdbc.update("UPDATE audit_action_catalog SET module_name='现场人工分类' WHERE source_system='platform' AND action_code='PLATFORM_MODEL_RELEASE_PROGRESS'");
        jdbc.execute(sql);
        assertThat(catalog.resolve("platform", "PLATFORM_MODEL_RELEASE_PROGRESS").orElseThrow().moduleName()).isEqualTo("现场人工分类");
    }
}
