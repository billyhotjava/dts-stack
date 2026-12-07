package com.yuzhi.dts.analytics.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenImportRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsUserRepository;
import com.yuzhi.dts.analytics.service.AnalyticsSessionService;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sprint108 F1-T02 against a real PostgreSQL: Liquibase up to 0056 on an empty database, the import queries, the
 * screen row lock and the HTTP flow. H2 cannot run this module's changelog (it stops at 0052), so this only runs with
 * -Ddts.it.postgres=true and spring.datasource.* pointing at a scratch PostgreSQL.
 */
// Screen grants stay local: there is no platform permission service in the test.
@SpringBootTest(properties = "dts.analytics.screen-permission.platform-source-enabled=false")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@EnabledIfSystemProperty(named = "dts.it.postgres", matches = "true")
class ScreenImportPostgresIT {
    private static final String R3 = "{\"id\":\"gpmc-eqp-tracking\",\"name\":\"设备跟踪\",\"components\":[]}";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AnalyticsUserRepository userRepository;

    @Autowired
    private AnalyticsSessionService sessionService;

    @Autowired
    private AnalyticsScreenRepository screenRepository;

    @Autowired
    private AnalyticsScreenImportRepository importRepository;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TransactionTemplate transactions;

    @Test
    void displayOrderPersistsIndependentlyOfDraftAndAppearsInTheList() throws Exception {
        Cookie owner = authenticate("order-owner@example.com");
        long id = createFromFile(owner);
        AnalyticsScreen before = screenRepository.findById(id).orElseThrow();
        assertThat(before.getDisplayOrder()).isNull();
        mockMvc.perform(patch("/api/screens/" + id + "/display-order").cookie(owner)
            .contentType(MediaType.APPLICATION_JSON).content("{\"displayOrder\":12}")).andExpect(status().isNoContent());
        AnalyticsScreen after = screenRepository.findById(id).orElseThrow();
        assertThat(after.getUpdatedAt()).isEqualTo(before.getUpdatedAt());
        assertThat(after.getDisplayOrder()).isEqualTo(12);
        JsonNode list = read(mockMvc.perform(get("/api/screens").cookie(owner))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(list).anySatisfy(row -> {
            assertThat(row.path("id").asLong()).isEqualTo(id);
            assertThat(row.path("displayOrder").asInt()).isEqualTo(12);
            assertThat(row.path("publishedVersionNo").isNull()).isTrue();
        });
        mockMvc.perform(patch("/api/screens/" + id + "/display-order").cookie(owner)
            .contentType(MediaType.APPLICATION_JSON).content("{\"displayOrder\":null}")).andExpect(status().isNoContent());
        assertThat(screenRepository.findById(id).orElseThrow().getDisplayOrder()).isNull();
    }

    @Test
    void migrationCreatesTheImportTable() {
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM information_schema.columns WHERE table_name = 'analytics_screen_import'", Integer.class))
            .isEqualTo(16);
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM pg_indexes WHERE tablename = 'analytics_screen_import' AND indexname IN "
                + "('idx_screen_import_screen', 'idx_screen_import_source')", Integer.class))
            .isEqualTo(2);
    }

    @Test
    void createMergeListRevertAndFindTheSource() throws Exception {
        Cookie session = authenticate("import-owner@example.com");
        long screenId = createFromFile(session);

        JsonNode latest = read(mockMvc.perform(get("/api/screens/" + screenId + "/imports/latest").cookie(session))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(latest.path("baseSource").asText()).isEqualTo("create");
        assertThat(latest.path("packageText").asText()).isEqualTo(R3);

        for (int round = 1; round <= 21; round++) {
            long base = importRepository.findFirstByScreenIdAndRevertedAtIsNullOrderByIdDesc(screenId).orElseThrow().getId();
            mockMvc.perform(post("/api/screens/" + screenId + "/imports").cookie(session)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mergeBody(screenId, "r" + round + ".json", base, "设备跟踪 r" + round).toString()))
                .andExpect(status().isOk());
        }

        JsonNode page = read(mockMvc.perform(get("/api/screens/" + screenId + "/imports?page=0&size=10").cookie(session))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(page.path("total").asLong()).isEqualTo(22);
        assertThat(page.path("items")).hasSize(10);
        assertThat(page.path("items").get(0).path("revertible").asBoolean()).isTrue();
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM analytics_screen_import WHERE screen_id = ? AND package_text IS NULL", Integer.class, screenId))
            .isEqualTo(1);
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM analytics_screen_import WHERE screen_id = ? AND before_config_json IS NULL", Integer.class,
            screenId)).isEqualTo(2);

        JsonNode sources = read(mockMvc.perform(get("/api/screens/import-sources/gpmc-eqp-tracking").cookie(session))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(sources.findValuesAsText("screenId")).contains(String.valueOf(screenId));

        long current = importRepository.findFirstByScreenIdAndRevertedAtIsNullOrderByIdDesc(screenId).orElseThrow().getId();
        mockMvc.perform(post("/api/screens/" + screenId + "/imports/" + current + "/revert").cookie(session))
            .andExpect(status().isOk());
        assertThat(screenRepository.findById(screenId).orElseThrow().getName()).isEqualTo("设备跟踪 r20");
        mockMvc.perform(post("/api/screens/" + screenId + "/imports/" + current + "/revert").cookie(session))
            .andExpect(status().isConflict());
    }

    @Test
    void theRowLockMakesASecondWriterWait() throws Exception {
        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setName("锁");
        screen.setClassification("INTERNAL");
        screen.setManualClassificationFloor("INTERNAL");
        screen.setArchived(false);
        long id = screenRepository.save(screen).getId();

        CountDownLatch locked = new CountDownLatch(1);
        AtomicReference<Instant> released = new AtomicReference<>();
        AtomicReference<Instant> acquired = new AtomicReference<>();
        Thread first = new Thread(() -> transactions.executeWithoutResult(status -> {
            screenRepository.findByIdForUpdate(id).orElseThrow();
            locked.countDown();
            try {
                Thread.sleep(1500);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            released.set(Instant.now());
        }));
        first.start();
        assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
        transactions.executeWithoutResult(status -> {
            screenRepository.findByIdForUpdate(id).orElseThrow();
            acquired.set(Instant.now());
        });
        first.join();
        assertThat(acquired.get()).isAfterOrEqualTo(released.get());
    }

    private long createFromFile(Cookie session) throws Exception {
        ObjectNode body = objectMapper.createObjectNode().put("name", "设备跟踪").put("classification", "INTERNAL");
        body.putArray("components");
        body.putObject("importSource").put("fileName", "gpmc-eqp-tracking-20261026-r3.json").put("packageText", R3);
        String created = mockMvc.perform(post("/api/screens").cookie(session)
                .contentType(MediaType.APPLICATION_JSON).content(body.toString()))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return read(created).path("id").asLong();
    }

    private ObjectNode mergeBody(long screenId, String fileName, long baseImportId, String name) {
        ObjectNode merged = objectMapper.createObjectNode().put("name", name).put("width", 1920).put("height", 1080);
        merged.putArray("components");
        ObjectNode body = objectMapper.createObjectNode()
            .put("fileName", fileName)
            .put("packageText", R3)
            .put("baseSource", "stored")
            .put("baseImportId", baseImportId)
            .put("expectedUpdatedAt", screenRepository.findById(screenId).orElseThrow().getUpdatedAt().toString());
        body.set("mergedConfig", merged);
        return body;
    }

    private Cookie authenticate(String email) {
        AnalyticsUser user = userRepository.findByEmailIgnoreCase(email).orElseGet(() -> {
            AnalyticsUser row = new AnalyticsUser();
            row.setEmail(email);
            row.setFirstName("Import");
            row.setLastName("Owner");
            row.setPasswordHash("test-hash");
            row.setSuperuser(true);
            row.setActive(true);
            return userRepository.save(row);
        });
        return new Cookie("metabase.SESSION", sessionService.createSession(user.getId()).toString());
    }

    private JsonNode read(String json) throws Exception {
        return objectMapper.readTree(json);
    }
}
