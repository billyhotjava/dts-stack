package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.IntegrationTest;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogDatasetGrant;
import com.yuzhi.dts.platform.domain.catalog.CatalogMaskingRule;
import com.yuzhi.dts.platform.domain.catalog.CatalogRowFilterRule;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetGrantRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMaskingRuleRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogRowFilterRuleRepository;
import com.yuzhi.dts.platform.repository.explore.QueryExecutionRepository;
import com.yuzhi.dts.platform.repository.explore.ResultSetRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.service.audit.AuditForwarderService;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@AutoConfigureMockMvc
@IntegrationTest
@TestPropertySource(properties = {
    "spring.datasource.hikari.maximum-pool-size=5"
})
class ExplorePolicyEnforcementIT {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private Environment environment;

    @Autowired
    private InfraDataSourceRepository dataSourceRepository;

    @Autowired
    private CatalogDatasetRepository datasetRepository;

    @Autowired
    private CatalogRowFilterRuleRepository rowFilterRuleRepository;

    @Autowired
    private CatalogMaskingRuleRepository maskingRuleRepository;

    @Autowired
    private CatalogDatasetGrantRepository grantRepository;

    @Autowired
    private QueryExecutionRepository executionRepository;

    @Autowired
    private ResultSetRepository resultSetRepository;

    @MockBean
    private AuditForwarderService auditForwarderService;

    private UUID createdSourceId;
    private UUID createdDatasetId;
    private String createdTable;
    private final List<UUID> deactivatedSourceIds = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            if (createdTable != null) {
                jdbcTemplate.execute("drop table if exists mart." + createdTable);
            }
            executionRepository.deleteAll();
            resultSetRepository.deleteAll();
            grantRepository.deleteAll();
            rowFilterRuleRepository.deleteAll();
            maskingRuleRepository.deleteAll();
            if (createdDatasetId != null) {
                datasetRepository.findById(createdDatasetId).ifPresent(ds -> {
                    ds.setEnabled(false);
                    datasetRepository.saveAndFlush(ds);
                });
            }
            if (createdSourceId != null) {
                dataSourceRepository.findById(createdSourceId).ifPresent(src -> {
                    src.setStatus("INACTIVE");
                    dataSourceRepository.saveAndFlush(src);
                });
            }
            for (UUID id : deactivatedSourceIds) {
                dataSourceRepository.findById(id).ifPresent(src -> {
                    src.setStatus("ACTIVE");
                    dataSourceRepository.saveAndFlush(src);
                });
            }
            deactivatedSourceIds.clear();
        });
    }

    @Test
    @WithMockUser(username = "analyst1", authorities = "ROLE_INTERNAL")
    void previewAndExecuteEnforceRowFilterAndMaskingWithoutSecurityColumnsInPostgres() throws Exception {
        createdTable = "orders_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            jdbcTemplate.execute("create schema if not exists mart");
            jdbcTemplate.execute(
                "create table mart." + createdTable + " (id int primary key, phone text, region text)"
            );
            jdbcTemplate.update(
                "insert into mart." + createdTable + " (id, phone, region) values (1, '13812345678', 'EAST'), (2, '13987654321', 'WEST')"
            );

            for (InfraDataSource existing : dataSourceRepository.findByStatusIgnoreCase("ACTIVE")) {
                existing.setStatus("INACTIVE");
                dataSourceRepository.saveAndFlush(existing);
                deactivatedSourceIds.add(existing.getId());
            }

            InfraDataSource ds = new InfraDataSource();
            ds.setName("explore-it-pg-" + UUID.randomUUID());
            ds.setType("POSTGRESQL");
            ds.setJdbcUrl(environment.getRequiredProperty("spring.datasource.url"));
            ds.setUsername(environment.getProperty("spring.datasource.username"));
            String pgPass = environment.getProperty("spring.datasource.password", "");
            ds.setSecureKeyVersion("PLAINTEXT");
            ds.setSecureProps(("{\"password\":\"" + pgPass + "\"}").getBytes(StandardCharsets.UTF_8));
            ds.setStatus("ACTIVE");
            createdSourceId = dataSourceRepository.saveAndFlush(ds).getId();

            CatalogDataset dataset = new CatalogDataset();
            dataset.setName(createdTable);
            dataset.setSourceId(createdSourceId);
            dataset.setType("POSTGRESQL");
            dataset.setClassification("INTERNAL");
            dataset.setOwnerDept("D01");
            dataset.setHiveDatabase("mart");
            dataset.setHiveTable(createdTable);
            dataset.setEnabled(true);
            CatalogDataset persisted = datasetRepository.saveAndFlush(dataset);
            createdDatasetId = persisted.getId();

            CatalogRowFilterRule rowRule = new CatalogRowFilterRule();
            rowRule.setDataset(persisted);
            rowRule.setRoles("ROLE_INTERNAL");
            rowRule.setExpression("region = 'EAST'");
            rowFilterRuleRepository.saveAndFlush(rowRule);

            CatalogMaskingRule maskingRule = new CatalogMaskingRule();
            maskingRule.setDataset(persisted);
            maskingRule.setColumn("phone");
            maskingRule.setFunction("PHONE_MASK");
            maskingRuleRepository.saveAndFlush(maskingRule);

            CatalogDatasetGrant grant = new CatalogDatasetGrant();
            grant.setDataset(persisted);
            grant.setGrantType("DATA_ACCESS");
            grant.setGranteeUsername("analyst1");
            grant.setCanQuery(true);
            grant.setCanPreview(true);
            grant.setValidFrom(Instant.now().minus(1, ChronoUnit.HOURS));
            grant.setValidTo(Instant.now().plus(1, ChronoUnit.HOURS));
            grantRepository.saveAndFlush(grant);
        });

        Map<String, Object> request = Map.of(
            "datasetId",
            createdDatasetId.toString(),
            "sql",
            "select id, phone, region from mart." + createdTable
        );

        mockMvc
            .perform(
                post("/api/explore/query/preview")
                    .with(csrf())
                    .header("X-Active-Dept", "D01")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsBytes(request))
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value(200))
            .andExpect(jsonPath("$.data.effectiveSql").value(containsString("region = 'EAST'")))
            .andExpect(jsonPath("$.data.rows", hasSize(1)))
            .andExpect(jsonPath("$.data.rows[0].region").value("EAST"))
            .andExpect(jsonPath("$.data.rows[0].phone").value("138****5678"))
            .andExpect(jsonPath("$.data.masking.maskedColumns", hasItem("phone")))
            .andExpect(jsonPath("$.data.masking.ruleCount").value(1));

        MvcResult execMvcResult = mockMvc
            .perform(
                post("/api/explore/execute")
                    .with(csrf())
                    .header("X-Active-Dept", "D01")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsBytes(request))
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value(200))
            .andExpect(jsonPath("$.data.effectiveSql").value(containsString("region = 'EAST'")))
            .andExpect(jsonPath("$.data.rows", hasSize(1)))
            .andExpect(jsonPath("$.data.rows[0].phone").value("138****5678"))
            .andExpect(jsonPath("$.data.masking.maskedColumns", hasItem("phone")))
            .andExpect(jsonPath("$.data.masking.ruleCount").value(1))
            .andReturn();

        JsonNode execNode = objectMapper.readTree(execMvcResult.getResponse().getContentAsString());
        assertThat(execNode.path("data").path("executionId").asText()).isNotBlank();
    }
}
