package com.yuzhi.dts.admin.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.repository.PortalMenuRepository;
import com.yuzhi.dts.admin.repository.PortalMenuVisibilityRepository;
import com.yuzhi.dts.admin.repository.SystemConfigRepository;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.liquibase.LiquibaseAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.AuditorAware;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * S10DC-163：全新安装（纯 Liquibase master.xml + 首次门户菜单读取）后，门户菜单不得出现未翻译的
 * titleKey 占位行（如 sys.nav.portal.governanceClassification），也不得出现同一 titleKey 的重复可见菜单。
 *
 * <p>20260922_01 bootstrap 为 20260916_03 排序迁移补齐只含 titleKey 的占位行，20260916_03 随后写入种子哈希，
 * 应用首次启动因此走非破坏性种子维护而不是整树重置；占位行没有 key/entryKey，种子无法匹配，于是与种子
 * 新建的正式菜单并存，前端把占位行的 titleKey 原样显示成菜单名。
 *
 * <p>本机 Docker 镜像与默认不同时可用 {@code -Ddts.test.postgres-image=postgres:18.4} 覆盖。
 */
@DataJpaTest(
    properties = {
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.liquibase.change-log=classpath:config/liquibase/master.xml",
        "spring.jpa.properties.hibernate.default_schema=public",
    }
)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(
    {
        DataSourceAutoConfiguration.class,
        HibernateJpaAutoConfiguration.class,
        LiquibaseAutoConfiguration.class,
        PortalMenuFreshInstallSeedIT.AuditingConfig.class,
    }
)
@Testcontainers
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class PortalMenuFreshInstallSeedIT {

    private static final String BOOTSTRAP_ACTOR = "portal-menu-bootstrap-20260922";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
        DockerImageName.parse(System.getProperty("dts.test.postgres-image", "postgres:17.4")).asCompatibleSubstituteFor("postgres")
    );

    @DynamicPropertySource
    static void datasourceProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.liquibase.url", POSTGRES::getJdbcUrl);
        registry.add("spring.liquibase.user", POSTGRES::getUsername);
        registry.add("spring.liquibase.password", POSTGRES::getPassword);
    }

    @TestConfiguration
    @EnableJpaAuditing(auditorAwareRef = "freshInstallTestAuditor")
    static class AuditingConfig {

        @Bean
        AuditorAware<String> freshInstallTestAuditor() {
            return () -> Optional.of("system");
        }
    }

    @Autowired
    private PortalMenuRepository menuRepository;

    @Autowired
    private PortalMenuVisibilityRepository visibilityRepository;

    @Autowired
    private SystemConfigRepository systemConfigRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("全新安装首次读取门户菜单后，可见菜单均有中文标题且同一 titleKey 只出现一次")
    void freshInstallMenuTreeHasNoUntranslatedBootstrapPlaceholders() throws Exception {
        PortalMenuService service = new PortalMenuService(
            menuRepository,
            visibilityRepository,
            systemConfigRepository,
            objectMapper,
            transactionManager
        );
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> service.findAllMenusOrdered());
        // 第二次读取模拟后续请求：种子维护必须幂等，不得再长出重复菜单。
        tx.executeWithoutResult(status -> service.findAllMenusOrdered());

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
            "select id, name, path, parent_id, deleted, metadata, created_by from portal_menu order by id"
        );
        Map<Long, Map<String, Object>> byId = new HashMap<>();
        for (Map<String, Object> row : rows) {
            byId.put(((Number) row.get("id")).longValue(), row);
        }

        List<String> untitled = new ArrayList<>();
        List<String> livePlaceholders = new ArrayList<>();
        Map<String, List<String>> visibleByTitleKey = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            if (!isVisible(row, byId)) {
                continue;
            }
            JsonNode metadata = readMetadata(row.get("metadata"));
            String titleKey = text(metadata, "titleKey");
            String describe = row.get("id") + ":" + row.get("name") + "@" + row.get("path");
            if (text(metadata, "title") == null) {
                untitled.add(describe);
            }
            if (BOOTSTRAP_ACTOR.equals(row.get("created_by")) && text(metadata, "key") == null) {
                livePlaceholders.add(describe);
            }
            if (titleKey != null) {
                visibleByTitleKey.computeIfAbsent(titleKey, k -> new ArrayList<>()).add(describe);
            }
        }
        Map<String, List<String>> duplicates = new LinkedHashMap<>();
        visibleByTitleKey.forEach((key, values) -> {
            if (values.size() > 1) {
                duplicates.put(key, values);
            }
        });

        assertThat(livePlaceholders).as("bootstrap 占位行不得留在可见菜单树中").isEmpty();
        assertThat(untitled).as("可见菜单必须带中文 title，否则前端会显示原始 titleKey").isEmpty();
        assertThat(duplicates).as("同一 titleKey 不得出现多个可见菜单").isEmpty();
        assertThat(visibleByTitleKey)
            .as("数据治理下的分级分类/质量管控/质量报告应各保留一个正式菜单")
            .containsKeys(
                "sys.nav.portal.governanceClassification",
                "sys.nav.portal.governanceQualityRules",
                "sys.nav.portal.governanceQualityReport"
            );
    }

    private boolean isVisible(Map<String, Object> row, Map<Long, Map<String, Object>> byId) {
        Map<String, Object> current = row;
        int guard = 0;
        while (current != null && guard++ < 32) {
            if (Boolean.TRUE.equals(current.get("deleted"))) {
                return false;
            }
            Object parentId = current.get("parent_id");
            if (parentId == null) {
                return true;
            }
            current = byId.get(((Number) parentId).longValue());
        }
        return false;
    }

    private JsonNode readMetadata(Object raw) throws Exception {
        if (raw == null || raw.toString().isBlank()) {
            return objectMapper.createObjectNode();
        }
        return objectMapper.readTree(raw.toString());
    }

    private static String text(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field)) {
            return null;
        }
        String value = node.get(field).asText();
        return value == null || value.isBlank() ? null : value;
    }
}
