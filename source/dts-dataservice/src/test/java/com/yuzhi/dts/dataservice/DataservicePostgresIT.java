package com.yuzhi.dts.dataservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.dataservice.audit.AuditOutboxRepository;
import com.yuzhi.dts.dataservice.access.AccessCache;
import com.yuzhi.dts.dataservice.access.CallCounter;
import com.yuzhi.dts.dataservice.data.PlatformDataApiClient;
import com.yuzhi.dts.dataservice.mdm.AdminOpenMdmClient;
import com.yuzhi.dts.dataservice.mdm.MdmDept;
import com.yuzhi.dts.dataservice.mdm.MdmExportResponse;
import com.yuzhi.dts.dataservice.mdm.MdmSnapshotSyncService;
import com.yuzhi.dts.dataservice.mdm.MdmUser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * End-to-end against a disposable PostgreSQL (Liquibase from scratch): management → token → open API.
 * Run with DTS_DATASERVICE_PG_URL / _USER / _PASSWORD pointing at an empty database.
 */
@EnabledIfEnvironmentVariable(named = "DTS_DATASERVICE_PG_URL", matches = ".+")
@SpringBootTest(properties = { "dts.dataservice.scheduling.enabled=false", "dts.dataservice.admin.service-token=it-token" })
@AutoConfigureMockMvc
class DataservicePostgresIT {

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("DTS_DATASERVICE_PG_URL"));
        registry.add("spring.datasource.username", () -> System.getenv("DTS_DATASERVICE_PG_USER"));
        registry.add("spring.datasource.password", () -> System.getenv("DTS_DATASERVICE_PG_PASSWORD"));
    }

    private static final Path FIXTURES = Path.of("../dts-common/src/test/resources/contracts/open-mdm/v1");

    @Autowired
    MockMvc mvc;

    @Autowired
    ObjectMapper mapper;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MdmSnapshotSyncService sync;

    @Autowired
    CallCounter callCounter;

    @Autowired
    AccessCache accessCache;

    @MockitoBean
    AdminOpenMdmClient adminClient;

    @MockitoBean
    PlatformDataApiClient platformClient;

    @Autowired
    AuditOutboxRepository outbox;

    @Test
    void rejectedAuditLeavesTheQueueAndTheBacklog() {
        jdbc.execute("truncate ds_audit_outbox");
        java.time.Instant now = java.time.Instant.now();
        UUID rejected = UUID.randomUUID();
        UUID waiting = UUID.randomUUID();
        outbox.insert(rejected, "APP_CREATE", "{}", now);
        outbox.insert(waiting, "OPEN_MDM_QUERY", "{}", now);
        outbox.markRejected(rejected, 1, "HTTP_422");

        assertThat(outbox.findDue(now.plusSeconds(3600), 10)).extracting(AuditOutboxRepository.PendingEvent::id)
            .containsExactly(waiting);
        assertThat(outbox.countPending()).isEqualTo(1);
        assertThat(outbox.countRejected()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select last_error from ds_audit_outbox where id = ?", String.class, rejected))
            .isEqualTo("HTTP_422");
    }

    @Test
    void fullOpenApiFlow() throws Exception {
        jdbc.execute(
            "truncate ds_call_counter_daily, ds_app_product_grant, ds_app_api_grant, ds_app_ip_allow, ds_app_token, ds_external_app, " +
            "ds_mdm_dept_snapshot, ds_mdm_user_snapshot, ds_snapshot_state, ds_audit_outbox"
        );

        // 1. Before the first sync the open API answers 503 (ADR-8), never an empty list.
        String token = provisionApp("oa_it", List.of("mdm.depts", "mdm.users"), List.of("10.1.2.0/24"));
        mvc.perform(open("/openapi/mdm/v1/users", token, "10.1.2.3")).andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));

        // 2. Sync the shared contract fixtures.
        when(adminClient.fetchDepts()).thenReturn(read("depts.json", MdmDept.class));
        when(adminClient.fetchUsers()).thenReturn(read("users.json", MdmUser.class));
        sync.syncAll();
        assertThat(jdbc.queryForObject("select count(*) from ds_mdm_user_snapshot", Integer.class)).isEqualTo(4);

        // 3. Successful calls, all four parameter combinations, guide field order, X-Data-As-Of.
        String body = mvc
            .perform(open("/openapi/mdm/v1/users", token, "10.1.2.3"))
            .andExpect(status().isOk())
            .andExpect(header().string("X-Data-As-Of", "2026-11-16 10:00:00"))
            .andExpect(jsonPath("$.status").value(200))
            .andExpect(jsonPath("$.code").isEmpty())
            .andExpect(jsonPath("$.data.length()").value(4))
            .andReturn()
            .getResponse()
            .getContentAsString();
        JsonNode first = mapper.readTree(body).get("data").get(0);
        assertThat(fieldNames(first)).containsExactly(
            "diepId", "userCode", "userName", "status", "sort", "identityCard", "securityLevel", "orgCode", "deptCode",
            "createTime", "updateTime", "partnerCodes"
        );
        assertThat(first.get("identityCard").asText()).isEmpty();
        assertThat(first.get("userCode").asText()).isEqualTo("zhangsan");
        mvc.perform(open("/openapi/mdm/v1/users?status=1", token, "10.1.2.3")).andExpect(jsonPath("$.data.length()").value(3));
        mvc.perform(open("/openapi/mdm/v1/users?orgCode=9012", token, "10.1.2.3")).andExpect(jsonPath("$.data.length()").value(4));
        mvc.perform(open("/openapi/mdm/v1/users?status=0&orgCode=9012", token, "10.1.2.3")).andExpect(jsonPath("$.data.length()").value(1));
        mvc
            .perform(open("/openapi/mdm/v1/depts", token, "10.1.2.3"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].deptCode").value("9012"))
            .andExpect(jsonPath("$.data[0].status").value("1"))
            .andExpect(jsonPath("$.data[3].deptCode").value("LOCAL01"));

        // 4. Error codes of the guide §6.
        mvc.perform(open("/openapi/mdm/v1/users?status=9", token, "10.1.2.3")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("PARAM_INVALID"));
        mvc.perform(open("/openapi/mdm/v1/users", token, "10.9.9.9")).andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("IP_NOT_ALLOWED"));
        mvc.perform(open("/openapi/mdm/v1/users", "dtsmdm_wrong", "10.1.2.3")).andExpect(status().isUnauthorized());
        String limited = provisionApp("hr_it", List.of("mdm.depts"), List.of("10.1.2.3"));
        mvc.perform(open("/openapi/mdm/v1/users", limited, "10.1.2.3")).andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("API_NOT_AUTHORIZED"));
        mvc.perform(get("/openapi/mdm/v1/ping")).andExpect(status().isOk()).andExpect(jsonPath("$.message").value("OK"));

        // 5. Statistics and audit outbox.
        callCounter.flush();
        Long calls = jdbc.queryForObject(
            "select sum(c.calls) from ds_call_counter_daily c join ds_external_app a on a.id = c.app_id where a.app_code = 'oa_it'",
            Long.class
        );
        assertThat(calls).isEqualTo(8L);
        Integer audits = jdbc.queryForObject("select count(*) from ds_audit_outbox where action = 'OPEN_MDM_QUERY'", Integer.class);
        assertThat(audits).isGreaterThanOrEqualTo(10);
        String outbox = jdbc.queryForObject("select string_agg(payload::text, ' ') from ds_audit_outbox", String.class);
        assertThat(outbox).doesNotContain(token).doesNotContain("张三");

        // 6. Revocation takes effect immediately on this instance.
        String appId = jdbc.queryForObject("select id::text from ds_external_app where app_code = 'oa_it'", String.class);
        String tokenId = jdbc.queryForObject(
            "select t.id::text from ds_app_token t join ds_external_app a on a.id = t.app_id where a.app_code = 'oa_it'",
            String.class
        );
        mvc.perform(manage(post("/api/apps/" + appId + "/tokens/" + tokenId + "/revoke"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.tokens[0].state").value("REVOKED"));
        mvc.perform(open("/openapi/mdm/v1/users", token, "10.1.2.3")).andExpect(status().isUnauthorized());

        // 7. A shrunken payload is refused and the old snapshot keeps serving.
        when(adminClient.fetchUsers()).thenReturn(new MdmExportResponse<>("v1", "2026-11-16 11:00:00", 0, List.of()));
        assertThat(sync.syncUsers()).isEqualTo(MdmSnapshotSyncService.Outcome.FAILED);
        assertThat(jdbc.queryForObject("select count(*) from ds_mdm_user_snapshot", Integer.class)).isEqualTo(4);

        // 8. Management list (single statement with aggregates) and stats.
        mvc.perform(manage(get("/api/apps?keyword=it"))).andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2));
        mvc
            .perform(manage(get("/api/apps/" + appId + "/stats?days=7")))
            .andExpect(jsonPath("$.data.items.length()").value(2))
            .andExpect(jsonPath("$.data.items[0].apiCode").value("mdm.depts"))
            .andExpect(jsonPath("$.data.items[0].calls").value(1))
            .andExpect(jsonPath("$.data.items[1].apiCode").value("mdm.users"))
            .andExpect(jsonPath("$.data.items[1].calls").value(7))
            // 503 before the first sync, 400 bad status, 403 wrong IP
            .andExpect(jsonPath("$.data.items[1].denied").value(3));
        mvc.perform(get("/api/apps")).andExpect(status().isUnauthorized());
    }

    /** Sprint110 F6: one app token for master data and data APIs; the app's highest level travels to platform. */
    @Test
    void dataApiFlowWithTheSameAppToken() throws Exception {
        jdbc.execute("truncate ds_call_counter_daily, ds_app_product_grant, ds_app_api_grant, ds_app_ip_allow, ds_app_token, ds_external_app, ds_audit_outbox");
        when(platformClient.catalog()).thenReturn(
            List.of(
                new PlatformDataApiClient.CatalogEntry("contract_summary", "合同汇总", "INTERNAL", null, null, null),
                new PlatformDataApiClient.CatalogEntry("salary", "工资", "SECRET", null, null, null)
            )
        );
        String token = provisionApp("fin_it", List.of("mdm.users", "data.contract_summary"), List.of("10.1.2.3"));
        String appId = jdbc.queryForObject("select id::text from ds_external_app where app_code = 'fin_it'", String.class);
        mvc
            .perform(
                manage(put("/api/apps/" + appId)).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"appName\":\"fin_it 系统\",\"status\":\"ACTIVE\",\"maxLevel\":\"INTERNAL\"}")
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.maxLevel").value("INTERNAL"))
            .andExpect(jsonPath("$.data.dataCatalogAvailable").value(true));
        mvc
            .perform(manage(put("/api/apps/" + appId + "/grants")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"apiCodes\":[\"data.contract_summary\",\"data.salary\"]}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("LEVEL_ABOVE_APP_MAX"));
        accessCache.invalidateAll();

        when(platformClient.query(org.mockito.ArgumentMatchers.eq("contract_summary"), org.mockito.ArgumentMatchers.eq(false),
            org.mockito.ArgumentMatchers.eq("fin_it"), org.mockito.ArgumentMatchers.eq("INTERNAL"), org.mockito.ArgumentMatchers.any()))
            .thenReturn(new PlatformDataApiClient.QueryOutcome(java.util.Map.of("code", "contract_summary", "rows", List.of()), null));
        mvc
            .perform(open("/openapi/data/v1/contract_summary", token, "10.1.2.3", "{\"limit\":5}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.code").value("contract_summary"));
        mvc.perform(open("/openapi/data/v1/salary", token, "10.1.2.3", "{}")).andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("API_NOT_AUTHORIZED"));

        when(platformClient.query(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyBoolean(),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
            .thenThrow(new PlatformDataApiClient.PlatformUnavailable("TRANSPORT_ConnectException"));
        mvc.perform(open("/openapi/data/v1/contract_summary", token, "10.1.2.3", "{}")).andExpect(status().isServiceUnavailable());

        Integer dataAudits = jdbc.queryForObject("select count(*) from ds_audit_outbox where action = 'OPEN_DATA_QUERY'", Integer.class);
        assertThat(dataAudits).isEqualTo(3);
        callCounter.flush();
        assertThat(jdbc.queryForObject(
            "select sum(denied) from ds_call_counter_daily where api_code = 'data.contract_summary'", Long.class
        )).isEqualTo(1L);

        // Sprint110 F7: the data product page reads grants and call totals per API.
        Long calls = jdbc.queryForObject(
            "select sum(calls) from ds_call_counter_daily where api_code = 'data.contract_summary'", Long.class
        );
        mvc
            .perform(manage(get("/api/api-usage").param("codes", "data.contract_summary", "data.salary")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.days").value(7))
            .andExpect(jsonPath("$.data.items[0].apiCode").value("data.contract_summary"))
            .andExpect(jsonPath("$.data.items[0].apps[0].appCode").value("fin_it"))
            .andExpect(jsonPath("$.data.items[0].calls").value(calls))
            .andExpect(jsonPath("$.data.items[0].denied").value(1))
            .andExpect(jsonPath("$.data.items[1].apiCode").value("data.salary"))
            // not granted: no apps, and the refused call above still counts
            .andExpect(jsonPath("$.data.items[1].apps").isEmpty())
            .andExpect(jsonPath("$.data.items[1].denied").value(1));
        mvc.perform(manage(get("/api/api-usage").param("codes", "bad code"))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/api-usage").param("codes", "data.contract_summary")).andExpect(status().isUnauthorized());
    }

    @Test
    void grantProductAllowsOnlyItsPublishedMembersUntilExpiry() throws Exception {
        var productId = java.util.UUID.randomUUID();
        when(platformClient.catalog()).thenReturn(List.of(
            new PlatformDataApiClient.CatalogEntry("pack.one", "成员", "INTERNAL", null, productId, "pack")));
        String token = provisionApp("prod_it", List.of("mdm.users"), List.of("10.1.2.3"));
        String app = jdbc.queryForObject("select id::text from ds_external_app where app_code='prod_it'", String.class);
        String url = "/api/apps/" + app + "/product-grants/" + productId;
        mvc.perform(manage(put(url)).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isOk());
        assertThat(jdbc.queryForObject(
            "select payload #>> '{details,decision,change,appId}' from ds_audit_outbox " +
            "where action='PRODUCT_SHARING_GRANT' and payload #>> '{details,decision,productId}'=?",
            String.class, productId.toString())).isEqualTo(app);
        when(platformClient.query(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyBoolean(),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
            .thenReturn(new PlatformDataApiClient.QueryOutcome(java.util.Map.of("rows", List.of()), null));
        mvc.perform(open("/openapi/data/v1/pack.one", token, "10.1.2.3", "{}")).andExpect(status().isOk());
        mvc.perform(open("/openapi/data/v1/pack.other", token, "10.1.2.3", "{}")).andExpect(status().isForbidden());
        jdbc.update("update ds_app_product_grant set expires_at=current_timestamp - interval '1 second' where product_id=?", productId);
        accessCache.invalidateAll();
        mvc.perform(open("/openapi/data/v1/pack.one", token, "10.1.2.3", "{}")).andExpect(status().isForbidden());
        callCounter.flush();
        mvc.perform(manage(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(url))).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select count(*) from ds_app_product_grant where product_id=?", Integer.class, productId)).isZero();
    }

    private static MockHttpServletRequestBuilder open(String uri, String token, String ip, String body) {
        return post(uri).header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content(body).with(request -> {
            request.setRemoteAddr(ip);
            return request;
        });
    }

    private String provisionApp(String code, List<String> grants, List<String> cidrs) throws Exception {
        String created = mvc
            .perform(
                manage(post("/api/apps"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"appCode\":\"" + code + "\",\"appName\":\"" + code + " 系统\",\"ownerUnit\":\"信息中心\"}")
            )
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
        String id = mapper.readTree(created).at("/data/id").asText();
        mvc.perform(manage(put("/api/apps/" + id + "/grants")).contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(java.util.Map.of("apiCodes", grants)))).andExpect(status().isOk());
        mvc.perform(manage(put("/api/apps/" + id + "/ips")).contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(java.util.Map.of("cidrs", cidrs)))).andExpect(status().isOk());
        String issued = mvc
            .perform(manage(post("/api/apps/" + id + "/tokens")).contentType(MediaType.APPLICATION_JSON).content("{\"ttlDays\":30}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
        String token = mapper.readTree(issued).at("/data/token").asText();
        Integer plain = jdbc.queryForObject("select count(*) from ds_app_token where token_sha256 = ? or token_hint = ?", Integer.class, token, token);
        assertThat(plain).isZero();
        accessCache.invalidateAll();
        return token;
    }

    private <T> MdmExportResponse<T> read(String file, Class<T> type) throws Exception {
        return mapper.readValue(
            Files.readAllBytes(FIXTURES.resolve(file)),
            mapper.getTypeFactory().constructParametricType(MdmExportResponse.class, type)
        );
    }

    private static MockHttpServletRequestBuilder open(String uri, String token, String ip) {
        return get(uri).header("Authorization", "Bearer " + token).with(request -> {
            request.setRemoteAddr(ip);
            return request;
        });
    }

    private static MockHttpServletRequestBuilder manage(MockHttpServletRequestBuilder builder) {
        return builder.header("X-DTS-User", "opadmin").header("X-DTS-Roles", "ROLE_OP_ADMIN");
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        Iterator<String> it = node.fieldNames();
        it.forEachRemaining(names::add);
        return names;
    }
}
