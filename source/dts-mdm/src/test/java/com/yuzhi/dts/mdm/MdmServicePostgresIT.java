package com.yuzhi.dts.mdm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * End-to-end integration test against real PostgreSQL 17.6 (Liquibase from scratch):
 * health, pairwise auth, global deptCode uniqueness, person-vs-account separation,
 * maintenance-owner guard, monotonic change_seq State-Pull feed, Open-MDM v1 wire parity,
 * and stock migration / reconciliation / row-level rollback.
 */
@Testcontainers
@SpringBootTest(
    properties = {
        "dts.mdm.service-tokens.dts-dataservice=it-ds-token",
        "dts.mdm.service-tokens.dts-admin=it-admin-token",
        "dts.mdm.service-tokens.dts-mdm-cli=it-cli-token",
    }
)
@AutoConfigureMockMvc
class MdmServicePostgresIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6")
        .withDatabaseName("dts_mdm")
        .withUsername("dts_mdm")
        .withPassword("dts_mdm_it");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    javax.sql.DataSource dataSource;

    @Autowired
    ObjectMapper mapper;

    @BeforeEach
    void resetTables() {
        jdbc.execute(
            "TRUNCATE mdm_migration_row_log, mdm_change_log, mdm_person_import_detail, mdm_person, mdm_organization RESTART IDENTITY"
        );
    }

    @Test
    void healthIsPublicAndInternalEndpointsRequirePairwiseToken() throws Exception {
        mvc
            .perform(get("/management/health"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("UP"))
            .andExpect(jsonPath("$.components.mdm.status").value("UP"))
            .andExpect(jsonPath("$.components.mdm.details.organizations").value(0));

        mvc.perform(get("/api/internal/open-mdm/v1/depts")).andExpect(status().isUnauthorized());
        mvc
            .perform(get("/api/internal/open-mdm/v1/depts").header("X-DTS-Service", "dts-dataservice").header("X-DTS-Service-Token", "bad"))
            .andExpect(status().isUnauthorized());
        mvc
            .perform(asDataservice(get("/api/internal/open-mdm/v1/depts")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.version").value("v1"))
            .andExpect(jsonPath("$.count").value(0));
    }

    @Test
    void orgAndPersonCrudEnforcesGlobalDeptUniquenessPersonAccountSeparationAndChangeSeq() throws Exception {
        // Create root org + child org
        mvc
            .perform(
                asAdmin(post("/api/internal/mdm/v1/orgs"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"deptCode\":\"9012\",\"deptName\":\"示例研究所\",\"shortName\":\"示例所\",\"orgCode\":\"9012\",\"sourceType\":\"MDM\"}")
            )
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.deptCode").value("9012"))
            .andExpect(jsonPath("$.data.maintenanceOwner").value("MDM"));

        // Case-insensitive duplicate deptCode is rejected globally with 409
        mvc
            .perform(
                asAdmin(post("/api/internal/mdm/v1/orgs"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"deptCode\":\"DTS-Lab01\",\"parentDeptCode\":\"9012\",\"deptName\":\"本地实验室\",\"sourceType\":\"LOCAL\"}")
            )
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.maintenanceOwner").value("LOCAL"));

        mvc
            .perform(
                asAdmin(post("/api/internal/mdm/v1/orgs"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"deptCode\":\"dts-lab01\",\"parentDeptCode\":\"9012\",\"deptName\":\"重复大小写\",\"sourceType\":\"LOCAL\"}")
            )
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("DEPT_CODE_DUPLICATE"));

        // Local org with blank deptCode automatically gets DTS- prefix
        String autoOrgBody = mvc
            .perform(
                asAdmin(post("/api/internal/mdm/v1/orgs"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"parentDeptCode\":\"9012\",\"deptName\":\"自动编码部门\",\"sourceType\":\"LOCAL\"}")
            )
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertThat(mapper.readTree(autoOrgBody).at("/data/deptCode").asText()).startsWith("DTS-");

        // Person WITHOUT login account (account = null) is valid
        mvc
            .perform(
                asAdmin(post("/api/internal/mdm/v1/persons"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"personCode\":\"P_NO_ACC\",\"fullName\":\"无账号人员\",\"deptCode\":\"dts-lab01\",\"securityLevel\":\"GENERAL\"}")
            )
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.personCode").value("P_NO_ACC"))
            .andExpect(jsonPath("$.data.account").isEmpty())
            .andExpect(jsonPath("$.data.deptCode").value("DTS-Lab01")); // canonicalized!

        // Person WITH login account; second person cannot bind same account case-insensitively
        mvc
            .perform(
                asAdmin(post("/api/internal/mdm/v1/persons"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"personCode\":\"P001\",\"account\":\"ZhangSan\",\"fullName\":\"张三\",\"deptCode\":\"9012\",\"securityLevel\":\"IMPORTANT\"}"
                    )
            )
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.account").value("ZhangSan"));

        mvc
            .perform(
                asAdmin(post("/api/internal/mdm/v1/persons"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"personCode\":\"P002\",\"account\":\"zhangsan\",\"fullName\":\"冲突账号\",\"deptCode\":\"9012\"}")
            )
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ACCOUNT_DUPLICATE"));

        // Monotonic State-Pull incremental feed with paging
        String page1 = mvc
            .perform(asAdmin(get("/api/internal/open-mdm/v1/changes?afterSeq=0&limit=2")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.count").value(2))
            .andExpect(jsonPath("$.hasMore").value(true))
            .andReturn()
            .getResponse()
            .getContentAsString();
        JsonNode p1 = mapper.readTree(page1);
        long cursor1 = p1.get("nextSeq").asLong();
        assertThat(cursor1).isEqualTo(2L);

        String page2 = mvc
            .perform(asAdmin(get("/api/internal/open-mdm/v1/changes?afterSeq=" + cursor1 + "&limit=10")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.count").value(3))
            .andExpect(jsonPath("$.hasMore").value(false))
            .andReturn()
            .getResponse()
            .getContentAsString();
        JsonNode p2 = mapper.readTree(page2);
        assertThat(p2.get("nextSeq").asLong()).isEqualTo(p2.get("latestSeq").asLong()).isEqualTo(5L);

        // Open-MDM export contract verification (orgCode inherited from parent 9012, wire field order exact)
        String deptsJson = mvc
            .perform(asDataservice(get("/api/internal/open-mdm/v1/depts")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.count").value(3))
            .andExpect(jsonPath("$.items[1].deptCode").value("DTS-Lab01"))
            .andExpect(jsonPath("$.items[1].orgCode").value("9012"))
            .andExpect(jsonPath("$.items[1].status").value("1"))
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertThat(fieldNames(mapper.readTree(deptsJson).get("items").get(0))).containsExactly(
            "diepId", "type", "deptName", "shortName", "deptCode", "parentCode", "status", "sort", "orgCode", "createTime", "changeTime"
        );

        String usersJson = mvc
            .perform(asDataservice(get("/api/internal/open-mdm/v1/users")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.count").value(2))
            .andExpect(jsonPath("$.items[0].userCode").value("P_NO_ACC"))
            .andExpect(jsonPath("$.items[0].orgCode").value("9012"))
            .andExpect(jsonPath("$.items[1].securityLevel").value("1"))
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertThat(fieldNames(mapper.readTree(usersJson).get("items").get(0))).containsExactly(
            "diepId", "userCode", "userName", "status", "sort", "securityLevel", "orgCode", "deptCode", "createTime", "updateTime", "partnerCodes"
        );
        assertThat(usersJson).doesNotContain("identityCard");
    }

    @Test
    void institutionalMdmSyncEnforcesMaintenanceAuthorityGuardAndRecordsImportDetail() throws Exception {
        // Create a LOCAL org that MDM must never overtake
        mvc
            .perform(
                asAdmin(post("/api/internal/mdm/v1/orgs"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"deptCode\":\"DTS-LOCAL\",\"deptName\":\"本地自建部门\",\"orgCode\":\"9012\",\"sourceType\":\"LOCAL\"}")
            )
            .andExpect(status().isCreated());

        // 1. Initial institutional MDM sync creates MDM org 901201 + person u100, while skipping LOCAL org
        mvc
            .perform(
                asAdmin(post("/api/internal/mdm/v1/mdm-sync"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        """
                        {
                          "batchId": "inst-batch-1",
                          "orgs": [
                            {"deptCode": "901201", "parentCode": "", "deptName": "院方一部", "orgCode": "9012", "status": "1", "sort": "1"},
                            {"deptCode": "DTS-LOCAL", "parentCode": "", "deptName": "试图覆盖本地", "status": "1"}
                          ],
                          "persons": [
                            {
                              "userCode": "u100",
                              "account": "u100",
                              "userName": "王工",
                              "deptCode": "901201",
                              "diepId": "D-100",
                              "sort": "5",
                              "securityLevel": "2",
                              "status": 1,
                              "partnerCodes": ["u100_p1", "u100_p2"],
                              "rawAttributes": {"identityCard": "110101198801019999"}
                            }
                          ]
                        }
                        """
                    )
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.orgsApplied").value(1))
            .andExpect(jsonPath("$.data.orgsSkippedProtected").value(1))
            .andExpect(jsonPath("$.data.personsApplied").value(1));

        // Verify raw import detail recorded AND identityCard never leaks on Open-MDM export
        Integer importCount = jdbc.queryForObject("SELECT COUNT(*) FROM mdm_person_import_detail WHERE person_code = 'u100'", Integer.class);
        assertThat(importCount).isEqualTo(1);
        String exportedUsers = mvc
            .perform(asDataservice(get("/api/internal/open-mdm/v1/users")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].partnerCodes").value("u100_p1,u100_p2"))
            .andExpect(jsonPath("$.items[0].securityLevel").value("2"))
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertThat(exportedUsers).doesNotContain("identityCard").doesNotContain("110101198801019999");

        // 2. MDM explicitly disables u100 -> ownership hands off to LOCAL
        mvc
            .perform(
                asAdmin(post("/api/internal/mdm/v1/mdm-sync"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"batchId\":\"inst-batch-2\",\"persons\":[{\"userCode\":\"u100\",\"userName\":\"王工\",\"deptCode\":\"901201\",\"status\":0}]}")
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.personsApplied").value(1));

        mvc
            .perform(asAdmin(get("/api/internal/mdm/v1/persons/u100")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.maintenanceOwner").value("LOCAL"))
            .andExpect(jsonPath("$.data.mdmEnabled").value(0));

        // 3. Locally reassign u100 to DTS-LOCAL while MDM is disabled
        mvc
            .perform(
                asAdmin(put("/api/internal/mdm/v1/persons/u100"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"deptCode\":\"DTS-LOCAL\",\"status\":1}")
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.deptCode").value("DTS-LOCAL"))
            .andExpect(jsonPath("$.data.maintenanceOwner").value("LOCAL"));

        // 4. MDM sync with missing or unknown status MUST NOT steal LOCAL ownership or revert deptCode!
        mvc
            .perform(
                asAdmin(post("/api/internal/mdm/v1/mdm-sync"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"batchId\":\"inst-batch-3\",\"persons\":[{\"userCode\":\"u100\",\"userName\":\"王工\",\"deptCode\":\"901201\",\"status\":\"UNKNOWN_CODE\"}]}"
                    )
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.personsApplied").value(0))
            .andExpect(jsonPath("$.data.personsSkippedProtected").value(1));

        mvc
            .perform(asAdmin(get("/api/internal/mdm/v1/persons/u100")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.deptCode").value("DTS-LOCAL"))
            .andExpect(jsonPath("$.data.maintenanceOwner").value("LOCAL"));

        // 5. Explicit MDM enabled (status=1) reclaims ownership for MDM-sourced u100
        mvc
            .perform(
                asAdmin(post("/api/internal/mdm/v1/mdm-sync"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"batchId\":\"inst-batch-4\",\"persons\":[{\"userCode\":\"u100\",\"userName\":\"王工\",\"deptCode\":\"901201\",\"status\":1}]}")
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.personsApplied").value(1));

        mvc
            .perform(asAdmin(get("/api/internal/mdm/v1/persons/u100")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.deptCode").value("901201"))
            .andExpect(jsonPath("$.data.maintenanceOwner").value("MDM"));
    }

    @Test
    void stockMigrationReconcileAndRowLevelRollbackSkipsBusinessModifiedRows() throws Exception {
        // Conflict detection: duplicate case-insensitive deptCode fails closed without writing
        mvc
            .perform(
                asCli(post("/api/internal/mdm/v1/migration/import"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        """
                        {
                          "batchId": "bad-batch",
                          "dryRun": false,
                          "orgs": [
                            {"deptCode": "D01", "deptName": "部门一"},
                            {"deptCode": "d01", "deptName": "大小写冲突"}
                          ]
                        }
                        """
                    )
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.applied").value(false))
            .andExpect(jsonPath("$.data.conflicts.length()").value(1));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mdm_organization", Integer.class)).isZero();

        String validStockPayload =
            """
            {
              "batchId": "stock-20261202",
              "dryRun": %s,
              "orgs": [
                {"deptCode": "9012", "deptName": "总院", "orgCode": "9012", "sourceType": "MDM", "maintenanceOwner": "MDM", "enabled": true},
                {"deptCode": "901201", "parentDeptCode": "9012", "deptName": "一部", "sourceType": "MDM", "maintenanceOwner": "MDM", "enabled": true}
              ],
              "persons": [
                {"personCode": "P10", "account": "p10", "fullName": "甲员工", "deptCode": "901201", "securityLevel": "GENERAL", "sourceType": "MDM", "maintenanceOwner": "MDM", "mdmEnabled": 1, "status": 1},
                {"personCode": "P20", "account": "p20", "fullName": "乙员工", "deptCode": "901201", "securityLevel": "IMPORTANT", "sourceType": "MDM", "maintenanceOwner": "MDM", "mdmEnabled": 1, "status": 1}
              ]
            }
            """;

        // 1. Dry-run reports exact counts without mutating DB
        mvc
            .perform(asCli(post("/api/internal/mdm/v1/migration/import")).contentType(MediaType.APPLICATION_JSON).content(validStockPayload.formatted("true")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.dryRun").value(true))
            .andExpect(jsonPath("$.data.applied").value(false))
            .andExpect(jsonPath("$.data.orgsInserted").value(2))
            .andExpect(jsonPath("$.data.personsInserted").value(2));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mdm_person", Integer.class)).isZero();

        // 2. Apply stock migration
        mvc
            .perform(asCli(post("/api/internal/mdm/v1/migration/import")).contentType(MediaType.APPLICATION_JSON).content(validStockPayload.formatted("false")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.applied").value(true))
            .andExpect(jsonPath("$.data.orgsInserted").value(2))
            .andExpect(jsonPath("$.data.personsInserted").value(2));

        // 3. Reconcile matches 100%
        mvc
            .perform(
                asCli(post("/api/internal/mdm/v1/migration/reconcile"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        """
                        {
                          "expectedOrgs": [
                            {"deptCode": "9012", "deptName": "总院", "orgCode": "9012", "enabled": true},
                            {"deptCode": "901201", "parentDeptCode": "9012", "deptName": "一部", "enabled": true}
                          ],
                          "expectedPersons": [
                            {"personCode": "P10", "account": "p10", "fullName": "甲员工", "deptCode": "901201", "securityLevel": "GENERAL", "mdmEnabled": 1, "status": 1},
                            {"personCode": "P20", "account": "p20", "fullName": "乙员工", "deptCode": "901201", "securityLevel": "IMPORTANT", "mdmEnabled": 1, "status": 1}
                          ]
                        }
                        """
                    )
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.matched").value(true))
            .andExpect(jsonPath("$.data.diffs").isEmpty());

        // 4. Business modifies P20 (transfers P20 to 9012) after migration
        mvc
            .perform(
                asAdmin(put("/api/internal/mdm/v1/persons/P20"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"deptCode\":\"9012\"}")
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.deptCode").value("9012"));

        // 5. Row-level rollback reverts P10, 901201, 9012, while SKIPPING business-modified P20!
        mvc
            .perform(
                asCli(post("/api/internal/mdm/v1/migration/rollback"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"batchId\":\"stock-20261202\",\"dryRun\":false}")
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.totalLogged").value(4))
            .andExpect(jsonPath("$.data.rolledBack").value(3))
            .andExpect(jsonPath("$.data.skippedModified").value(1));

        // Verify P10/901201/9012 deleted, and P20 preserved with business modification!
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mdm_organization", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mdm_person", Integer.class)).isEqualTo(1);
        mvc
            .perform(asAdmin(get("/api/internal/mdm/v1/persons/P20")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.deptCode").value("9012"));
    }

    @Test
    void concurrentOutOfOrderTransactionsNeverSkipLowerChangeSeq() throws Exception {
        // TX1 starts first and inserts change_seq=1, staying uncommitted while TX2 inserts change_seq=2 and commits.
        try (java.sql.Connection tx1 = dataSource.getConnection()) {
            tx1.setAutoCommit(false);
            long seq1;
            try (
                java.sql.PreparedStatement ps = tx1.prepareStatement(
                    "INSERT INTO mdm_change_log (entity_type, entity_code, change_type, payload_json, changed_at, created_xid) " +
                    "VALUES ('PERSON', 'P_CONC_1', 'UPSERT', CAST(? AS jsonb), CURRENT_TIMESTAMP, pg_current_xact_id()) RETURNING change_seq"
                )
            ) {
                ps.setString(1, "{\"personCode\":\"P_CONC_1\",\"account\":\"conc1\",\"deptCode\":\"9012\",\"mdmEnabled\":1}");
                try (java.sql.ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    seq1 = rs.getLong(1);
                }
            }

            // TX2 runs concurrently on another connection, obtains seq2 > seq1, and commits immediately!
            mvc
                .perform(
                    asAdmin(post("/api/internal/mdm/v1/orgs"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deptCode\":\"9012\",\"deptName\":\"并发总院\",\"orgCode\":\"9012\",\"sourceType\":\"MDM\"}")
                )
                .andExpect(status().isCreated());

            // While TX1 is still uncommitted, pg_snapshot_xmin holds back TX2's change_seq so consumers NEVER skip seq1!
            mvc
                .perform(asAdmin(get("/api/internal/open-mdm/v1/changes?afterSeq=0&limit=10")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(0))
                .andExpect(jsonPath("$.nextSeq").value(0))
                .andExpect(jsonPath("$.latestSeq").value(0))
                .andExpect(jsonPath("$.items").isEmpty());

            // Now TX1 commits -> both seq1 and seq2 become visible in strict monotonic order!
            tx1.commit();

            String afterCommit = mvc
                .perform(asAdmin(get("/api/internal/open-mdm/v1/changes?afterSeq=0&limit=10")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(2))
                .andExpect(jsonPath("$.items[0].changeSeq").value(seq1))
                .andExpect(jsonPath("$.items[0].entityCode").value("P_CONC_1"))
                .andExpect(jsonPath("$.items[1].entityCode").value("9012"))
                .andReturn()
                .getResponse()
                .getContentAsString();
            JsonNode root = mapper.readTree(afterCommit);
            long seq2 = root.at("/items/1/changeSeq").asLong();
            assertThat(seq2).isGreaterThan(seq1);
            assertThat(root.get("nextSeq").asLong()).isEqualTo(seq2);
            assertThat(root.get("latestSeq").asLong()).isEqualTo(seq2);
        }
    }

    private static MockHttpServletRequestBuilder asDataservice(MockHttpServletRequestBuilder b) {
        return b.header("X-DTS-Service", "dts-dataservice").header("X-DTS-Service-Token", "it-ds-token");
    }

    private static MockHttpServletRequestBuilder asAdmin(MockHttpServletRequestBuilder b) {
        return b.header("X-DTS-Service", "dts-admin").header("X-DTS-Service-Token", "it-admin-token");
    }

    private static MockHttpServletRequestBuilder asCli(MockHttpServletRequestBuilder b) {
        return b.header("X-DTS-Service", "dts-mdm-cli").header("X-DTS-Service-Token", "it-cli-token");
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        Iterator<String> it = node.fieldNames();
        it.forEachRemaining(names::add);
        return names;
    }
}
