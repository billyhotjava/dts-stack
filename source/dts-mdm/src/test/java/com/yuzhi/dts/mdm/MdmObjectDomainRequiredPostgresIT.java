package com.yuzhi.dts.mdm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Actor;
import com.yuzhi.dts.mdm.config.MdmApprovalProperties;
import com.yuzhi.dts.mdm.config.MdmProperties;
import com.yuzhi.dts.mdm.repository.MdmApprovalTicketRepository;
import com.yuzhi.dts.mdm.repository.MdmBusinessRecordRepository;
import com.yuzhi.dts.mdm.repository.MdmObjectDefinitionRepository;
import com.yuzhi.dts.mdm.service.MdmApiException;
import com.yuzhi.dts.mdm.service.MdmApprovalTickets;
import com.yuzhi.dts.mdm.service.MdmBusinessRecordService;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService.Scope;
import java.sql.Connection;
import java.util.UUID;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class MdmObjectDomainRequiredPostgresIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    private static final String MASTER = "config/liquibase/master.xml";
    /** Change sets up to and including 0011; 0012 introduces approval tickets. */
    private static final int BEFORE_APPROVAL_TICKETS = 14;

    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;

    @BeforeEach
    void createSchema() {
        String schema = "mdm_" + UUID.randomUUID().toString().replace("-", "");
        String jdbcUrl = POSTGRES.getJdbcUrl();
        var base = new DriverManagerDataSource(jdbcUrl, POSTGRES.getUsername(), POSTGRES.getPassword());
        new JdbcTemplate(base).execute("CREATE SCHEMA " + schema);
        String separator = jdbcUrl.contains("?") ? "&" : "?";
        dataSource = new DriverManagerDataSource(jdbcUrl + separator + "currentSchema=" + schema,
            POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(dataSource);
    }

    @Test
    void freshInstallHasNoSeededObjectsAndRequiresDomainUuid() throws Exception {
        upgrade();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM mdm_object_definition", Integer.class)).isZero();
        assertThat(nullable("domain_id")).isFalse();
        assertThat(nullable("domain_code")).isTrue();
        jdbc.update("INSERT INTO mdm_object_definition (object_code, domain_id) VALUES ('NEW_OBJECT', ?)", UUID.randomUUID());
        assertThatThrownBy(() -> jdbc.update("INSERT INTO mdm_object_definition (object_code) VALUES ('NO_DOMAIN')"))
            .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void upgradesOnlyEmptyProjectRegistrationAndCanBeReapplied() throws Exception {
        startFromPreviousSchema();
        UUID domain = UUID.randomUUID();
        jdbc.update("INSERT INTO mdm_object_definition (object_code, domain_code, domain_id) VALUES ('EXISTING_OBJECT', 'PROCUREMENT', ?)", domain);

        upgrade();
        upgrade();

        assertThat(jdbc.queryForList("SELECT object_code FROM mdm_object_definition", String.class)).containsExactly("EXISTING_OBJECT");
        assertThat(jdbc.queryForObject("SELECT domain_id FROM mdm_object_definition WHERE object_code = 'EXISTING_OBJECT'", UUID.class)).isEqualTo(domain);
        assertThat(nullable("domain_id")).isFalse();
    }

    @Test
    void blocksUnboundDraftsUntilTheirConfirmedDirectoryDomainIsBound() throws Exception {
        startFromPreviousSchema();
        jdbc.update("""
            INSERT INTO mdm_object_definition_version (object_code, version, status, definition, author_id)
            VALUES ('PROJECT_ARCHIVE', 1, 'DRAFT', '{}'::jsonb, 'author')
            """);

        assertUpgradeBlocked();
        assertProjectIsPreserved();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mdm_object_definition_version WHERE object_code = 'PROJECT_ARCHIVE'", Integer.class))
            .isEqualTo(1);

        UUID domainId = UUID.randomUUID();
        jdbc.update("UPDATE mdm_object_definition SET domain_id = ? WHERE object_code = 'PROJECT_ARCHIVE'", domainId);
        upgrade();
        assertThat(nullable("domain_id")).isFalse();
        var definitions = new MdmObjectDefinitionService(new MdmObjectDefinitionRepository(jdbc, new ObjectMapper()), tickets());
        assertThat(definitions.catalog(new Scope(domainId, "PROJECT_ARCHIVE"), true).versions()).hasSize(1);
        assertThat(definitions.list(UUID.randomUUID(), true)).isEmpty();
    }

    @Test
    void preservesPublishedRecordsAcrossFailedUpgradeAndConfirmedBinding() throws Exception {
        startFromPreviousSchema();
        UUID recordId = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO mdm_object_definition_version
                (object_code, version, status, definition, author_id, reviewer_id, publisher_id, submitted_at, reviewed_at, published_at)
            VALUES ('PROJECT_ARCHIVE', 1, 'PUBLISHED',
                '{"name":"项目档案","businessKey":"project_no","fields":[{"code":"project_no","dataType":"STRING"}]}'::jsonb,
                'author', 'reviewer', 'publisher', now(), now(), now())
            """);
        jdbc.update("""
            INSERT INTO mdm_business_record (id, object_code, business_key, owner_department_code)
            VALUES (?, 'PROJECT_ARCHIVE', 'R1', 'D1')
            """, recordId);
        jdbc.update("""
            INSERT INTO mdm_business_record_version
                (record_id, object_code, version, definition_version, request_id, request_fingerprint, status, change_kind,
                 record_data, classification, author_id, reviewer_id, publisher_id, submitted_at, reviewed_at, published_at)
            VALUES (?, 'PROJECT_ARCHIVE', 1, 1, ?, 'fingerprint', 'PUBLISHED', 'UPSERT',
                '{"project_no":"R1"}'::jsonb, 2, 'author', 'reviewer', 'publisher', now(), now(), now())
            """, recordId, UUID.randomUUID());
        jdbc.update("UPDATE mdm_business_record SET current_version = 1 WHERE id = ?", recordId);

        assertUpgradeBlocked();
        assertProjectIsPreserved();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mdm_business_record WHERE object_code = 'PROJECT_ARCHIVE'", Integer.class)).isEqualTo(1);

        UUID domainId = UUID.randomUUID();
        jdbc.update("UPDATE mdm_object_definition SET domain_id = ? WHERE object_code = 'PROJECT_ARCHIVE'", domainId);
        upgrade();
        upgrade();

        var mapper = new ObjectMapper();
        var service = new MdmBusinessRecordService(new MdmBusinessRecordRepository(new NamedParameterJdbcTemplate(jdbc), mapper),
            new MdmObjectDefinitionRepository(jdbc, mapper), tickets());
        var reader = new Actor("reader", false, false, false, "SECRET", "D1", false);
        assertThat(service.list(domainId, "PROJECT_ARCHIVE", reader, 0, 10, null).total()).isEqualTo(1);
        assertThat(service.detail(domainId, "PROJECT_ARCHIVE", recordId, reader).versions()).singleElement()
            .satisfies(version -> assertThat(version.values().path("project_no").asText()).isEqualTo("R1"));
        assertThatThrownBy(() -> service.detail(UUID.randomUUID(), "PROJECT_ARCHIVE", recordId, reader))
            .isInstanceOf(MdmApiException.class);
    }

    @Test
    void preservesSameObjectCodeInAnotherDomain() throws Exception {
        startFromPreviousSchema();
        jdbc.update("UPDATE mdm_object_definition SET domain_code = 'OTHER_DOMAIN' WHERE object_code = 'PROJECT_ARCHIVE'");

        assertUpgradeBlocked();
        assertProjectIsPreserved();
        assertThat(jdbc.queryForObject("SELECT domain_code FROM mdm_object_definition WHERE object_code = 'PROJECT_ARCHIVE'", String.class))
            .isEqualTo("OTHER_DOMAIN");
    }

    @Test
    void backfillsApprovalTicketsForSubmittedVersionsSoPendingReviewsCanStillBeDecided() throws Exception {
        applyChangeSets(BEFORE_APPROVAL_TICKETS);
        UUID domainId = UUID.randomUUID();
        UUID recordId = UUID.randomUUID();
        jdbc.update("INSERT INTO mdm_object_definition (object_code, domain_id) VALUES ('LEGACY_ITEM', ?)", domainId);
        String definition = "'{\"name\":\"存量对象\",\"businessKey\":\"item_no\",\"fields\":[{\"code\":\"item_no\",\"dataType\":\"STRING\"}]}'::jsonb";
        jdbc.update("INSERT INTO mdm_object_definition_version (object_code, version, status, definition, author_id, reviewer_id, "
            + "publisher_id, submitted_at, reviewed_at, published_at) VALUES ('LEGACY_ITEM', 1, 'PUBLISHED', " + definition
            + ", 'author', 'reviewer', 'publisher', now(), now(), now())");
        jdbc.update("INSERT INTO mdm_object_definition_version (object_code, version, based_on_version, status, definition, author_id, "
            + "reviewer_id, review_comment, submitted_at, reviewed_at) VALUES ('LEGACY_ITEM', 2, 1, 'REJECTED', " + definition
            + ", 'author', 'reviewer', '退回', now(), now())");
        jdbc.update("INSERT INTO mdm_object_definition_version (object_code, version, based_on_version, status, definition, author_id, "
            + "submitted_at) VALUES ('LEGACY_ITEM', 3, 1, 'IN_REVIEW', " + definition + ", 'author', now())");
        jdbc.update("INSERT INTO mdm_object_definition_version (object_code, version, based_on_version, status, definition, author_id) "
            + "VALUES ('LEGACY_ITEM', 4, 1, 'DRAFT', " + definition + ", 'author')");
        jdbc.update("INSERT INTO mdm_business_record (id, object_code, business_key, owner_department_code) VALUES (?, 'LEGACY_ITEM', 'I-1', 'D1')",
            recordId);
        jdbc.update("""
            INSERT INTO mdm_business_record_version
                (record_id, object_code, version, definition_version, request_id, request_fingerprint, status, change_kind,
                 record_data, classification, author_id, submitted_at)
            VALUES (?, 'LEGACY_ITEM', 1, 1, ?, 'fingerprint', 'IN_REVIEW', 'UPSERT', '{"item_no":"I-1"}'::jsonb, 1, 'author', now())
            """, recordId, UUID.randomUUID());

        upgrade();

        assertThat(jdbc.queryForList("""
            SELECT subject_type || ':' || version || ':' || status || ':' || provider || ':' || coalesce(decided_by, '-')
              FROM mdm_approval_ticket WHERE domain_id = ? ORDER BY subject_type, version
            """, String.class, domainId)).containsExactly(
            "DEFINITION:1:APPROVED:BUILTIN:reviewer", "DEFINITION:2:REJECTED:BUILTIN:reviewer", "DEFINITION:3:PENDING:BUILTIN:-",
            "RECORD:1:PENDING:BUILTIN:-"
        );
        var service = new MdmBusinessRecordService(new MdmBusinessRecordRepository(new NamedParameterJdbcTemplate(jdbc), new ObjectMapper()),
            new MdmObjectDefinitionRepository(jdbc, new ObjectMapper()), tickets());
        var reviewer = new Actor("reviewer", false, true, false, "INTERNAL", "D1", false);
        assertThat(service.approve(domainId, "LEGACY_ITEM", recordId, 1, 1, null, reviewer).reviewerId()).isEqualTo("reviewer");
        assertThat(jdbc.queryForObject("SELECT status FROM mdm_approval_ticket WHERE record_id = ?", String.class, recordId))
            .isEqualTo("APPROVED");
    }

    private MdmApprovalTickets tickets() {
        return new MdmApprovalTickets(
            new MdmApprovalTicketRepository(new NamedParameterJdbcTemplate(jdbc)), new MdmApprovalProperties(), new MdmProperties()
        );
    }

    private void assertUpgradeBlocked() {
        assertThatThrownBy(this::upgrade).hasRootCauseInstanceOf(PSQLException.class)
            .hasStackTraceContaining("MDM upgrade blocked: object registrations without a catalog domain UUID");
    }

    private void assertProjectIsPreserved() {
        assertThat(jdbc.queryForList("SELECT object_code FROM mdm_object_definition", String.class)).containsExactly("PROJECT_ARCHIVE");
        assertThat(nullable("domain_id")).isTrue();
        assertThat(nullable("domain_code")).isTrue();
    }

    private boolean nullable(String column) {
        return "YES".equals(jdbc.queryForObject("""
            SELECT is_nullable FROM information_schema.columns
            WHERE table_schema = current_schema() AND table_name = 'mdm_object_definition' AND column_name = ?
            """, String.class, column));
    }

    private void startFromPreviousSchema() throws Exception {
        applyChangeSets(8);
    }

    private void applyChangeSets(int count) throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (var liquibase = new Liquibase(MASTER, new ClassLoaderResourceAccessor(), database)) {
                liquibase.update(count, new Contexts(), new LabelExpression());
            }
        }
    }

    private void upgrade() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (var liquibase = new Liquibase(MASTER, new ClassLoaderResourceAccessor(), database)) {
                liquibase.update(new Contexts(), new LabelExpression());
            }
        }
    }
}
