package com.yuzhi.dts.mdm;

import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType.STRING;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.PUBLISHED;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.SUPERSEDED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Definition;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Field;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Version;
import com.yuzhi.dts.mdm.service.MdmApiException;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService.Scope;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest
class MdmObjectDefinitionPostgresIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    MdmObjectDefinitionService service;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void resetVersions() {
        jdbc.update("DELETE FROM mdm_object_definition_version");
        jdbc.update("DELETE FROM mdm_object_definition WHERE object_code <> 'PROJECT_ARCHIVE'");
        jdbc.update("UPDATE mdm_object_definition SET domain_id = NULL WHERE object_code = 'PROJECT_ARCHIVE'");
    }

    @Test
    void publishesOtherBusinessObjectsAndKeepsTheirScopeWhenCatalogCodesChange() {
        UUID financeId = UUID.randomUUID();
        var finance = new Scope(financeId, "FINANCE", "COST_CENTER");
        Definition definition = new Definition(
            "成本中心", null, "cost_center_code",
            List.of(new Field("cost_center_code", "中心编码", STRING, 64, true, null, List.of(), null)), "INTERNAL"
        );
        Version draft = service.register(finance, definition, "finance-author");
        assertThat(service.list(financeId, "FINANCE", false)).isEmpty();
        Version submitted = service.submit(finance, draft.version(), draft.revision(), null, "finance-author");
        Version approved = service.approve(finance, submitted.version(), submitted.revision(), "核对完成", "finance-reviewer");
        Version published = service.publish(finance, approved.version(), approved.revision(), null, "finance-author");

        var renamed = new Scope(financeId, "FINANCE_RENAMED", "COST_CENTER");
        assertThat(service.list(financeId, "FINANCE_RENAMED", false)).singleElement().satisfies(summary -> {
            assertThat(summary.name()).isEqualTo("成本中心");
            assertThat(summary.currentVersion()).isEqualTo(published.version());
        });
        assertThat(service.catalog(renamed, false).currentVersion()).isEqualTo(published.version());
        assertThat(service.recordDomain(renamed)).isEqualTo("FINANCE");

        UUID otherId = UUID.randomUUID();
        var reusedCode = new Scope(otherId, "FINANCE", "COST_CENTER");
        assertThat(service.list(otherId, "FINANCE", true)).isEmpty();
        assertError(() -> service.catalog(reusedCode, true), "MDM_OBJECT_NOT_FOUND");
        assertError(() -> service.recordWriteDomain(reusedCode), "MDM_OBJECT_NOT_FOUND");
        assertError(() -> service.register(new Scope(otherId, "HR", "MDM_PERSONNEL"), definition, "author"), "MDM_OBJECT_INVALID_DEFINITION");
        Definition incompatible = new Definition(definition.name(), null, definition.businessKey(), definition.fields(), "SECRET");
        assertError(() -> service.create(renamed, incompatible, "finance-author"), "MDM_OBJECT_INCOMPATIBLE_DEFINITION");
    }

    @Test
    void pinsTheExistingProjectDefinitionToTheFirstAuthorizedCatalogDomain() {
        UUID projectId = UUID.randomUUID();
        var project = new Scope(projectId, "Domain_Prj", "PROJECT_ARCHIVE");
        assertThat(service.catalog(project, true).versions()).isEmpty();
        Version draft = service.create(project, service.template(), "author");
        assertThat(service.catalog(project, true).versions()).containsExactly(draft);
        assertError(() -> service.catalog(new Scope(UUID.randomUUID(), "Domain_Prj", "PROJECT_ARCHIVE"), true), "MDM_OBJECT_NOT_FOUND");
        assertThat(service.catalog(new Scope(projectId, "Renamed_Project", "PROJECT_ARCHIVE"), true).versions()).containsExactly(draft);
        assertThat(service.containsProjectArchive(projectId, "Renamed_Project")).isTrue();
        assertThat(service.containsProjectArchive(UUID.randomUUID(), "Domain_Prj")).isFalse();
    }

    @Test
    void publishesReviewedVersionsAndKeepsPublishedHistorySeparateFromDraftsAndTheDirectoryFeed() {
        var catalog = service.catalog(true);
        assertThat(catalog.objectCode()).isEqualTo("PROJECT_ARCHIVE");
        assertThat(catalog.domainCode()).isEqualTo("Domain_Prj");
        assertThat(catalog.currentVersion()).isNull();
        assertThat(catalog.versions()).isEmpty();

        Version firstDraft = service.create(service.template(), "author");
        assertThat(service.catalog(false).versions()).isEmpty();
        Version firstPublished = publish(approve(firstDraft));
        assertThat(firstPublished.status()).isEqualTo(PUBLISHED);
        assertThat(firstPublished.authorId()).isEqualTo("author");
        assertThat(firstPublished.reviewerId()).isEqualTo("reviewer");
        assertThat(firstPublished.publisherId()).isEqualTo("publisher");
        assertThat(firstPublished.reviewComment()).isEqualTo("已核对数据字典");
        assertThat(firstPublished.publishedAt()).isNotNull();

        var compatible = withExtraOptionalField(firstPublished.definition());
        Version secondDraft = service.create(compatible, "author");
        assertThat(service.catalog(false).currentVersion()).isEqualTo(firstPublished.version());
        Version secondPublished = publish(approve(secondDraft));
        var history = service.catalog(false);
        assertThat(history.currentVersion()).isEqualTo(secondPublished.version());
        assertThat(history.versions()).extracting(Version::status).containsExactly(PUBLISHED, SUPERSEDED);
        assertThat(history.versions().get(1).definition()).isEqualTo(firstPublished.definition());
        assertThat(history.versions()).extracting(Version::reviewComment).containsOnlyNulls();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mdm_change_log", Integer.class)).isZero();
    }

    @Test
    void enforcesDraftOwnershipRevisionAndIndependentReviewAndRetainsRejectedVersion() {
        Version draft = service.create(service.template(), "author");
        assertError(() -> service.submit(draft.version(), draft.revision(), null, "another-user"), "MDM_OBJECT_AUTHOR_REQUIRED");
        Definition changed = withExtraOptionalField(draft.definition());
        Version updated = service.update(draft.version(), draft.revision(), changed, "author");
        assertThat(updated.definition()).isEqualTo(changed);
        assertThat(updated.revision()).isEqualTo(draft.revision() + 1);
        assertError(() -> service.update(draft.version(), draft.revision(), changed, "author"), "MDM_OBJECT_VERSION_CONFLICT");
        var submitted = service.submit(updated.version(), updated.revision(), null, "author");
        assertError(() -> service.approve(draft.version(), draft.revision(), null, "reviewer"), "MDM_OBJECT_VERSION_CONFLICT");
        assertError(() -> service.approve(submitted.version(), submitted.revision(), null, "author"), "MDM_OBJECT_SELF_REVIEW");
        assertError(() -> service.reject(submitted.version(), submitted.revision(), " ", "reviewer"), "MDM_OBJECT_INVALID_DEFINITION");
        var rejected = service.reject(submitted.version(), submitted.revision(), "补充字段说明", "reviewer");
        assertThat(rejected.reviewComment()).isEqualTo("补充字段说明");
        assertError(() -> service.publish(rejected.version(), rejected.revision(), null, "publisher"), "MDM_OBJECT_INVALID_STATE");
        assertThat(service.catalog(true).versions()).containsExactly(rejected);
        assertThat(service.catalog(false).versions()).isEmpty();
    }

    @Test
    void rejectsDestructiveChangesAndAllowsOnlyOnePublicationFromTheSameBase() throws Exception {
        Version first = publish(approve(service.create(service.template(), "author")));
        Definition definition = first.definition();
        List<Field> fields = new ArrayList<>(definition.fields());
        fields.removeIf(field -> field.code().equals("client_unit"));
        Definition destructive = new Definition(definition.name(), definition.description(), definition.businessKey(), fields);
        assertError(() -> service.create(destructive, "author"), "MDM_OBJECT_INCOMPATIBLE_DEFINITION");

        Version second = approve(service.create(withExtraOptionalField(definition), "author"));
        Version third = approve(service.create(withExtraOptionalField(definition), "author"));
        var ready = new CountDownLatch(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var firstResult = workers.submit(() -> tryPublish(second, ready));
            var secondResult = workers.submit(() -> tryPublish(third, ready));
            assertThat(List.of(firstResult.get(10, TimeUnit.SECONDS), secondResult.get(10, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder("published", "MDM_OBJECT_VERSION_CONFLICT");
        }
        assertThat(service.catalog(true).versions()).filteredOn(version -> version.status() == PUBLISHED).hasSize(1);
    }

    private String tryPublish(Version approved, CountDownLatch ready) throws InterruptedException {
        ready.countDown();
        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
        try {
            publish(approved);
            return "published";
        } catch (MdmApiException ex) {
            return ex.code();
        }
    }

    private Version approve(Version draft) {
        Version submitted = service.submit(draft.version(), draft.revision(), null, "author");
        return service.approve(submitted.version(), submitted.revision(), "已核对数据字典", "reviewer");
    }

    private Version publish(Version approved) {
        return service.publish(approved.version(), approved.revision(), null, "publisher");
    }

    private static Definition withExtraOptionalField(Definition definition) {
        List<Field> fields = new ArrayList<>(definition.fields());
        fields.add(new Field("project_note", "项目备注", STRING, 128, false, null, List.of(), null));
        return new Definition(definition.name(), definition.description(), definition.businessKey(), fields);
    }

    private static void assertError(Runnable call, String code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(MdmApiException.class, ex -> assertThat(ex.code()).isEqualTo(code));
    }
}
