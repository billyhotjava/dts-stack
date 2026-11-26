package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@EnabledIfEnvironmentVariable(named = "DTS_F2_PG_URL", matches = ".+")
class OdsTemplateAlignmentPostgresIT {

    @ParameterizedTest(name = "fetch template from platform = {0}")
    @ValueSource(booleans = {true, false})
    void createsTableWithDatabaseGeneratedPrimaryKeyAndImportTime(boolean fetchTemplate) throws Exception {
        String url = System.getenv("DTS_F2_PG_URL");
        String user = System.getenv("DTS_F2_PG_USER");
        String password = System.getenv("DTS_F2_PG_PASSWORD");
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).startsWith("f2_");

        String table = "ods_quality_" + UUID.randomUUID().toString().replace("-", "");
        String target = "public." + table;
        String templateCode = "quality_ncr_analytics:ods_quality_nonconforming";
        var mapper = new ObjectMapper();
        var task = new IngestionTask();
        task.setId(90L);
        task.setSourceType("txtfilereader");
        UUID dataSourceId = UUID.randomUUID();
        task.setDestinationConfig(mapper.valueToTree(Map.of("targetDataSourceId", dataSourceId.toString(), "table", target)));

        var taskRepository = mock(IngestionTaskRepository.class);
        when(taskRepository.findByIdForUpdate(task.getId())).thenReturn(Optional.of(task));
        var sourceResolver = mock(IngestionSourceResolver.class);
        when(sourceResolver.resolveJdbcInfo(dataSourceId)).thenReturn(
            new JdbcMetadataService.JdbcConnectionInfo(url, user, password, null, null, Map.of()));
        var platform = mock(PlatformInfraClient.class);
        var service = new OdsTemplateAlignmentService(
            taskRepository, new IngestionTargetResolver(), sourceResolver, new JdbcMetadataService(), null, platform, null, mapper);

        var columns = mapper.readTree("""
            [
              {"name":"id","dataType":"bigint","nullable":false,"primaryKey":true,"identity":true},
              {"name":"initiated_at","dataType":"text","nullable":true},
              {"name":"resp_unit","dataType":"text","nullable":true},
              {"name":"_dts_import_time","dataType":"timestamp","nullable":true,"defaultValue":"CURRENT_TIMESTAMP"}
            ]
            """);
        var requestBody = mapper.createObjectNode().put("templateCode", templateCode);
        if (fetchTemplate) {
            var template = mapper.createObjectNode()
                .put("id", "quality-ods-template").put("code", templateCode).put("tableName", table).put("revision", "2");
            template.set("columns", columns);
            when(platform.fetchOdsTemplate(templateCode)).thenReturn(template);
        } else {
            requestBody.put("tableName", table);
            requestBody.set("columns", columns);
        }
        var request = mapper.treeToValue(requestBody, OdsTemplateAlignmentService.AlignTemplateRequest.class);

        try {
            var result = service.alignTaskToTemplate(task.getId(), request);

            assertThat(result.tableCreated()).isTrue();
            assertThat(result.targetTable()).isEqualTo(target);
            assertThat(result.addedColumns()).containsExactly("id", "initiated_at", "resp_unit", "_dts_import_time");
            assertThat(jdbc.queryForMap("""
                SELECT data_type, is_nullable, is_identity, identity_generation
                FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = ? AND column_name = 'id'
                """, table)).containsAllEntriesOf(Map.of(
                    "data_type", "bigint", "is_nullable", "NO", "is_identity", "YES", "identity_generation", "BY DEFAULT"));
            assertThat(jdbc.queryForList("""
                SELECT a.attname
                FROM pg_index i
                JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = ANY(i.indkey)
                WHERE i.indrelid = ?::regclass AND i.indisprimary
                """, String.class, target)).containsExactly("id");
            assertThat(jdbc.queryForList("""
                SELECT column_name
                FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = ?
                    AND column_name IN ('initiated_at', 'resp_unit') AND data_type = 'text' AND is_nullable = 'YES'
                ORDER BY ordinal_position
                """, String.class, table)).containsExactly("initiated_at", "resp_unit");

            List<Long> ids = jdbc.queryForList(
                "INSERT INTO " + target + " (initiated_at, resp_unit) VALUES (?, ?), (?, ?) RETURNING id",
                Long.class, "2026-11-25 08:30", "质量部", "2026-11-26 13:05", "检验部");
            assertThat(ids).containsExactly(1L, 2L);
            assertThat(jdbc.queryForObject("SELECT count(_dts_import_time) FROM " + target, Long.class)).isEqualTo(2L);
        } finally {
            jdbc.execute("DROP TABLE IF EXISTS " + target);
        }
    }
}
