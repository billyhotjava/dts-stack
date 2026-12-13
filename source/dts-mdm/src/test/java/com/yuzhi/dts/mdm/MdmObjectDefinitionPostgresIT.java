package com.yuzhi.dts.mdm;

import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType.STRING;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Reference.ORGANIZATION;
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
@SpringBootTest(properties = "dts.mdm.approval.provider=BUILTIN")
class MdmObjectDefinitionPostgresIT {

    private static final Scope FINANCE_ACCOUNT = new Scope(UUID.fromString("502df440-f35f-4e3f-ad87-a099c831f9aa"), "FINANCE_ACCOUNT");
    private static final Scope OTHER_DOMAIN = new Scope(UUID.fromString("5946494b-ae61-47c6-89f6-f380c89d0e63"), "FINANCE_ACCOUNT");
    private static final Definition ACCOUNT = new Definition("会计科目", null, "account_code", "accounting_unit", null, "INTERNAL",
        List.of(
            new Field("account_code", "科目编码", STRING, 64, true, null, List.of(), null),
            new Field("accounting_unit", "归口单位", STRING, 64, true, ORGANIZATION, List.of(), null),
            new Field("account_name", "科目名称", STRING, 128, true, null, List.of(), null)
        ), List.of());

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
        jdbc.execute("""
            TRUNCATE mdm_approval_ticket, mdm_business_record_version, mdm_business_record,
                     mdm_business_code_counter, mdm_object_definition_version, mdm_object_definition
            """);
    }

    @Test
    void bindsObjectsToTheDomainUuidAndKeepsARegistrationCodeOnlyAsDisplayData() {
        Version draft = service.register(FINANCE_ACCOUNT, "FINANCE", ACCOUNT, "author");
        assertThat(service.list(FINANCE_ACCOUNT.domainId(), false)).isEmpty();
        Version submitted = service.submit(FINANCE_ACCOUNT, draft.version(), draft.revision(), null, "author");
        assertError(() -> service.approve(OTHER_DOMAIN, submitted.version(), submitted.revision(), null, "reviewer"), "MDM_OBJECT_NOT_FOUND");
        Version approved = service.approve(FINANCE_ACCOUNT, submitted.version(), submitted.revision(), "核对完成", "reviewer");
        Version published = publish(FINANCE_ACCOUNT, approved);

        // A change to the catalog code cannot affect access, as lookups only take the stable UUID.
        assertThat(service.list(FINANCE_ACCOUNT.domainId(), false)).singleElement().satisfies(summary -> {
            assertThat(summary.domainCode()).isEqualTo("FINANCE");
            assertThat(summary.currentVersion()).isEqualTo(published.version());
        });
        assertThat(service.catalog(FINANCE_ACCOUNT, false).currentVersion()).isEqualTo(published.version());
        assertThat(service.recordDomain(FINANCE_ACCOUNT)).isEqualTo(FINANCE_ACCOUNT.domainId());
        assertThat(service.list(OTHER_DOMAIN.domainId(), true)).isEmpty();
        assertError(() -> service.catalog(OTHER_DOMAIN, true), "MDM_OBJECT_NOT_FOUND");
        assertError(() -> service.recordWriteDomain(OTHER_DOMAIN), "MDM_OBJECT_NOT_FOUND");
        assertError(() -> service.register(new Scope(OTHER_DOMAIN.domainId(), "MDM_PERSONNEL"), null, ACCOUNT, "author"),
            "MDM_OBJECT_INVALID_DEFINITION");
        Definition incompatible = new Definition(ACCOUNT.name(), null, ACCOUNT.businessKey(), ACCOUNT.ownerDepartmentField(),
            ACCOUNT.classificationField(), "SECRET", ACCOUNT.fields(), ACCOUNT.rules());
        assertError(() -> service.create(FINANCE_ACCOUNT, incompatible, "author"), "MDM_OBJECT_INCOMPATIBLE_DEFINITION");
    }

    @Test
    void registersAnObjectInAnUncodedDomain() {
        Version draft = service.register(FINANCE_ACCOUNT, null, ACCOUNT, "author");
        assertThat(service.catalog(FINANCE_ACCOUNT, true).versions()).containsExactly(draft);
        assertThat(service.list(FINANCE_ACCOUNT.domainId(), true)).singleElement()
            .satisfies(summary -> assertThat(summary.domainCode()).isNull());
        assertThat(service.recordDomain(FINANCE_ACCOUNT)).isEqualTo(FINANCE_ACCOUNT.domainId());
    }

    @Test
    void publishesReviewedVersionsAndKeepsPublishedHistorySeparateFromDraftsAndTheDirectoryFeed() {
        Version firstDraft = service.register(FINANCE_ACCOUNT, "FINANCE", ACCOUNT, "author");
        assertThat(service.catalog(FINANCE_ACCOUNT, false).versions()).isEmpty();
        Version firstPublished = publish(FINANCE_ACCOUNT, approve(FINANCE_ACCOUNT, firstDraft));
        assertThat(firstPublished.status()).isEqualTo(PUBLISHED);
        assertThat(firstPublished.authorId()).isEqualTo("author");
        assertThat(firstPublished.reviewerId()).isEqualTo("reviewer");
        assertThat(firstPublished.publisherId()).isEqualTo("publisher");
        assertThat(firstPublished.reviewComment()).isEqualTo("已核对数据字典");
        assertThat(firstPublished.publishedAt()).isNotNull();

        var compatible = withExtraOptionalField(firstPublished.definition());
        Version secondDraft = service.create(FINANCE_ACCOUNT, compatible, "author");
        assertThat(service.catalog(FINANCE_ACCOUNT, false).currentVersion()).isEqualTo(firstPublished.version());
        Version secondPublished = publish(FINANCE_ACCOUNT, approve(FINANCE_ACCOUNT, secondDraft));
        var history = service.catalog(FINANCE_ACCOUNT, false);
        assertThat(history.currentVersion()).isEqualTo(secondPublished.version());
        assertThat(history.versions()).extracting(Version::status).containsExactly(PUBLISHED, SUPERSEDED);
        assertThat(history.versions().get(1).definition()).isEqualTo(firstPublished.definition());
        assertThat(history.versions()).extracting(Version::reviewComment).containsOnlyNulls();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mdm_change_log", Integer.class)).isZero();
    }

    @Test
    void enforcesDraftOwnershipRevisionAndIndependentReviewAndRetainsRejectedVersion() {
        Version draft = service.register(FINANCE_ACCOUNT, "FINANCE", ACCOUNT, "author");
        assertError(() -> service.submit(FINANCE_ACCOUNT, draft.version(), draft.revision(), null, "another-user"), "MDM_OBJECT_AUTHOR_REQUIRED");
        Definition changed = withExtraOptionalField(draft.definition());
        Version updated = service.update(FINANCE_ACCOUNT, draft.version(), draft.revision(), changed, "author");
        assertThat(updated.definition()).isEqualTo(changed);
        assertThat(updated.revision()).isEqualTo(draft.revision() + 1);
        assertError(() -> service.update(FINANCE_ACCOUNT, draft.version(), draft.revision(), changed, "author"), "MDM_OBJECT_VERSION_CONFLICT");
        var submitted = service.submit(FINANCE_ACCOUNT, updated.version(), updated.revision(), null, "author");
        assertError(() -> service.approve(FINANCE_ACCOUNT, draft.version(), draft.revision(), null, "reviewer"), "MDM_OBJECT_VERSION_CONFLICT");
        assertError(() -> service.approve(FINANCE_ACCOUNT, submitted.version(), submitted.revision(), null, "author"), "MDM_OBJECT_SELF_REVIEW");
        assertError(() -> service.reject(FINANCE_ACCOUNT, submitted.version(), submitted.revision(), " ", "reviewer"), "MDM_OBJECT_INVALID_DEFINITION");
        var rejected = service.reject(FINANCE_ACCOUNT, submitted.version(), submitted.revision(), "补充字段说明", "reviewer");
        assertThat(rejected.reviewComment()).isEqualTo("补充字段说明");
        assertError(() -> service.publish(FINANCE_ACCOUNT, rejected.version(), rejected.revision(), null, "publisher"), "MDM_OBJECT_INVALID_STATE");
        assertThat(service.catalog(FINANCE_ACCOUNT, true).versions()).containsExactly(rejected);
        assertThat(service.catalog(FINANCE_ACCOUNT, false).versions()).isEmpty();
    }

    @Test
    void rejectsDestructiveChangesAndAllowsOnlyOnePublicationFromTheSameBase() throws Exception {
        Version first = publish(FINANCE_ACCOUNT, approve(FINANCE_ACCOUNT, service.register(FINANCE_ACCOUNT, "FINANCE", ACCOUNT, "author")));
        Definition definition = first.definition();
        List<Field> fields = new ArrayList<>(definition.fields());
        fields.removeIf(field -> field.code().equals("account_name"));
        Definition destructive = withFields(definition, fields);
        assertError(() -> service.create(FINANCE_ACCOUNT, destructive, "author"), "MDM_OBJECT_INCOMPATIBLE_DEFINITION");

        Version second = approve(FINANCE_ACCOUNT, service.create(FINANCE_ACCOUNT, withExtraOptionalField(definition), "author"));
        Version third = approve(FINANCE_ACCOUNT, service.create(FINANCE_ACCOUNT, withExtraOptionalField(definition), "author"));
        var ready = new CountDownLatch(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var firstResult = workers.submit(() -> tryPublish(second, ready));
            var secondResult = workers.submit(() -> tryPublish(third, ready));
            assertThat(List.of(firstResult.get(10, TimeUnit.SECONDS), secondResult.get(10, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder("published", "MDM_OBJECT_VERSION_CONFLICT");
        }
        assertThat(service.catalog(FINANCE_ACCOUNT, true).versions()).filteredOn(version -> version.status() == PUBLISHED).hasSize(1);
    }

    @Test
    void preservesLegacyDraftsForRepairButPreventsSubmissionWithoutAValidOwnerRole() {
        Version draft = service.register(FINANCE_ACCOUNT, "FINANCE", ACCOUNT, "author");
        jdbc.update("UPDATE mdm_object_definition_version SET definition = definition - 'ownerDepartmentField' WHERE object_code = ?",
            FINANCE_ACCOUNT.objectCode());

        assertThat(service.catalog(FINANCE_ACCOUNT, true).versions()).singleElement()
            .satisfies(version -> assertThat(version.definition().ownerDepartmentField()).isNull());
        assertError(() -> service.submit(FINANCE_ACCOUNT, draft.version(), draft.revision(), null, "author"),
            "MDM_OBJECT_INVALID_DEFINITION");
        Version repaired = service.update(FINANCE_ACCOUNT, draft.version(), draft.revision(), ACCOUNT, "author");
        assertThat(publish(FINANCE_ACCOUNT, approve(FINANCE_ACCOUNT, repaired)).status()).isEqualTo(PUBLISHED);
    }

    private String tryPublish(Version approved, CountDownLatch ready) throws InterruptedException {
        ready.countDown();
        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
        try {
            publish(FINANCE_ACCOUNT, approved);
            return "published";
        } catch (MdmApiException ex) {
            return ex.code();
        }
    }

    private Version approve(Scope scope, Version draft) {
        Version submitted = service.submit(scope, draft.version(), draft.revision(), null, "author");
        return service.approve(scope, submitted.version(), submitted.revision(), "已核对数据字典", "reviewer");
    }

    private Version publish(Scope scope, Version approved) {
        return service.publish(scope, approved.version(), approved.revision(), null, "publisher");
    }

    private static Definition withExtraOptionalField(Definition definition) {
        List<Field> fields = new ArrayList<>(definition.fields());
        fields.add(new Field("account_note", "科目备注", STRING, 128, false, null, List.of(), null));
        return withFields(definition, fields);
    }

    private static Definition withFields(Definition definition, List<Field> fields) {
        return new Definition(definition.name(), definition.description(), definition.businessKey(), definition.ownerDepartmentField(),
            definition.classificationField(), definition.minimumClassification(), fields, definition.rules());
    }

    private static void assertError(Runnable call, String code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(MdmApiException.class, ex -> assertThat(ex.code()).isEqualTo(code));
    }
}
