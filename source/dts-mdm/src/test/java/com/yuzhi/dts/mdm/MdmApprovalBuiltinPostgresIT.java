package com.yuzhi.dts.mdm;

import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType.STRING;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Reference.ORGANIZATION;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.mdm.domain.MdmApproval.Decision;
import com.yuzhi.dts.mdm.domain.MdmApproval.Provider;
import com.yuzhi.dts.mdm.domain.MdmApproval.SubjectType;
import com.yuzhi.dts.mdm.domain.MdmApproval.Ticket;
import com.yuzhi.dts.mdm.domain.MdmApproval.TicketStatus;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Actor;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Version;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Definition;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Field;
import com.yuzhi.dts.mdm.service.MdmApiException;
import com.yuzhi.dts.mdm.service.MdmApprovalTickets;
import com.yuzhi.dts.mdm.service.MdmBusinessRecordService;
import com.yuzhi.dts.mdm.service.MdmExternalApprovalService;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService.Scope;
import java.util.List;
import java.util.UUID;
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

/** Built-in approval: every submission opens a ticket that the platform review closes. */
@Testcontainers
@SpringBootTest(properties = "dts.mdm.approval.provider=BUILTIN")
class MdmApprovalBuiltinPostgresIT {

    static final Scope ACCOUNT = new Scope(UUID.fromString("0d6b5f5e-1f43-4b2c-9a39-6f5cfd0b2f11"), "APPROVAL_ACCOUNT");
    static final Definition DEFINITION = new Definition("审批科目", null, "account_code", "accounting_unit", null, "INTERNAL", List.of(
        new Field("account_code", "科目编码", STRING, 64, true, null, List.of(), null),
        new Field("accounting_unit", "归口单位", STRING, 64, true, ORGANIZATION, List.of(), null)
    ), List.of());
    static final Actor OWNER = new Actor("owner", true, false, true, "CONFIDENTIAL", "DTS-S100", true);
    static final Actor REVIEWER = new Actor("reviewer", false, true, false, "CONFIDENTIAL", "DTS-REVIEW", true);

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    MdmObjectDefinitionService definitions;

    @Autowired
    MdmBusinessRecordService records;

    @Autowired
    MdmApprovalTickets tickets;

    @Autowired
    MdmExternalApprovalService external;

    @Autowired
    ObjectMapper mapper;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void reset() {
        jdbc.execute("""
            TRUNCATE mdm_approval_ticket, mdm_business_record_version, mdm_business_record,
                     mdm_business_code_counter, mdm_object_definition_version, mdm_object_definition
            """);
    }

    @Test
    void definitionSubmissionOpensABuiltinTicketThatOnlyAnotherModelReviewerSeesAndCloses() {
        var draft = definitions.register(ACCOUNT, null, DEFINITION, "author");
        var submitted = definitions.submit(ACCOUNT, draft.version(), draft.revision(), null, "author");

        Ticket ticket = single(tickets.submittedBy(ACCOUNT.domainId(), "author"));
        assertThat(ticket.subjectType()).isEqualTo(SubjectType.DEFINITION);
        assertThat(ticket.provider()).isEqualTo(Provider.BUILTIN);
        assertThat(ticket.status()).isEqualTo(TicketStatus.PENDING);
        assertThat(ticket.objectName()).isEqualTo("审批科目");
        assertThat(ticket.submittedRevision()).isEqualTo(submitted.revision());
        assertThat(tickets.pendingForReviewer(ACCOUNT.domainId(), REVIEWER, true)).containsExactly(ticket);
        assertThat(tickets.pendingForReviewer(ACCOUNT.domainId(), REVIEWER, false)).isEmpty();
        assertThat(tickets.pendingForReviewer(ACCOUNT.domainId(), new Actor("author", false, true, false, "PUBLIC", null, true), true))
            .isEmpty();
        assertThat(tickets.pendingForReviewer(UUID.randomUUID(), REVIEWER, true)).isEmpty();
        assertError(() -> external.decide(ticket.id(), Decision.APPROVE, "oa-user", null, null), "MDM_APPROVAL_CHANNEL_MISMATCH");

        definitions.approve(ACCOUNT, submitted.version(), submitted.revision(), "字段齐全", "reviewer");

        Ticket closed = single(tickets.submittedBy(ACCOUNT.domainId(), "author"));
        assertThat(closed.status()).isEqualTo(TicketStatus.APPROVED);
        assertThat(closed.decidedBy()).isEqualTo("reviewer");
        assertThat(closed.decisionComment()).isEqualTo("字段齐全");
        assertThat(closed.decidedAt()).isNotNull();
        assertThat(tickets.pendingForReviewer(ACCOUNT.domainId(), REVIEWER, true)).isEmpty();
    }

    @Test
    void recordTicketsFollowTheReviewerDepartmentAndClearance() {
        publishDefinition();
        Version internal = submitRecord("A-001", "DTS-S100", "INTERNAL");
        Version secret = submitRecord("A-002", "DTS-S100", "SECRET");
        submitRecord("A-003", "DTS-S200", "INTERNAL");

        var internalDepartment = new Actor("d-reviewer", false, true, false, "INTERNAL", "dts-s100", false);
        assertThat(tickets.pendingForReviewer(ACCOUNT.domainId(), internalDepartment, false))
            .extracting(Ticket::recordId).containsExactly(internal.recordId());
        assertThat(tickets.pendingForReviewer(ACCOUNT.domainId(), REVIEWER, false)).hasSize(3)
            .allSatisfy(ticket -> assertThat(ticket.businessKey()).startsWith("A-00"));
        assertThat(tickets.pendingForReviewer(ACCOUNT.domainId(), new Actor("no-review", false, false, false, "CONFIDENTIAL", null, true), true))
            .isEmpty();

        assertError(() -> records.reject(ACCOUNT.domainId(), ACCOUNT.objectCode(), secret.recordId(), secret.version(), secret.revision(),
            null, REVIEWER), "MDM_RECORD_INVALID_VALUES");
        records.reject(ACCOUNT.domainId(), ACCOUNT.objectCode(), secret.recordId(), secret.version(), secret.revision(), "编码有误", REVIEWER);

        assertThat(tickets.submittedBy(ACCOUNT.domainId(), OWNER.id())).filteredOn(ticket -> secret.recordId().equals(ticket.recordId()))
            .singleElement().satisfies(ticket -> {
                assertThat(ticket.status()).isEqualTo(TicketStatus.REJECTED);
                assertThat(ticket.decisionComment()).isEqualTo("编码有误");
            });
        assertThat(tickets.pendingForReviewer(ACCOUNT.domainId(), REVIEWER, false)).hasSize(2);
    }

    private void publishDefinition() {
        var draft = definitions.register(ACCOUNT, null, DEFINITION, "author");
        var submitted = definitions.submit(ACCOUNT, draft.version(), draft.revision(), null, "author");
        var approved = definitions.approve(ACCOUNT, submitted.version(), submitted.revision(), null, "reviewer");
        definitions.publish(ACCOUNT, approved.version(), approved.revision(), null, "publisher");
    }

    private Version submitRecord(String code, String department, String classification) {
        ObjectNode values = mapper.createObjectNode().put("account_code", code).put("accounting_unit", department);
        Version draft = records.create(ACCOUNT.domainId(), ACCOUNT.objectCode(), values, classification, UUID.randomUUID(), OWNER);
        return records.submit(ACCOUNT.domainId(), ACCOUNT.objectCode(), draft.recordId(), draft.version(), draft.revision(), null, OWNER);
    }

    private static Ticket single(List<Ticket> found) {
        assertThat(found).hasSize(1);
        return found.getFirst();
    }

    static void assertError(Runnable call, String code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(MdmApiException.class, ex -> assertThat(ex.code()).isEqualTo(code));
    }
}
