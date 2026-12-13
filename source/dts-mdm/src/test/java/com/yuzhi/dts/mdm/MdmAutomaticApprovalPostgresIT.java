package com.yuzhi.dts.mdm;

import static com.yuzhi.dts.mdm.MdmApprovalBuiltinPostgresIT.*;
import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.mdm.domain.MdmApproval.TicketStatus;
import com.yuzhi.dts.mdm.service.MdmApprovalTickets;
import com.yuzhi.dts.mdm.service.MdmBusinessRecordService;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest
class MdmAutomaticApprovalPostgresIT {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired MdmObjectDefinitionService definitions;
    @Autowired MdmBusinessRecordService records;
    @Autowired MdmApprovalTickets tickets;
    @Autowired ObjectMapper mapper;

    @Test
    void unconfiguredDefinitionAndRecordAreApprovedAndHaveNoPendingTicket() {
        var draft = definitions.register(ACCOUNT, null, DEFINITION, "author");
        var result = definitions.submit(ACCOUNT, draft.version(), draft.revision(), null, "author");
        assertThat(result.status().name()).isEqualTo("APPROVED");
        assertThat(tickets.submittedBy(ACCOUNT.domainId(), "author")).singleElement().satisfies(ticket -> {
            assertThat(ticket.status()).isEqualTo(TicketStatus.APPROVED);
            assertThat(ticket.decidedBy()).isEqualTo("system");
        });
        definitions.publish(ACCOUNT, result.version(), result.revision(), null, "publisher");
        var values = mapper.createObjectNode().put("account_code", "A01").put("accounting_unit", "DTS-S100");
        var row = records.create(ACCOUNT.domainId(), ACCOUNT.objectCode(), values, "INTERNAL", UUID.randomUUID(), OWNER);
        var approved = records.submit(ACCOUNT.domainId(), ACCOUNT.objectCode(), row.recordId(), row.version(), row.revision(), null, OWNER);
        assertThat(approved.status().name()).isEqualTo("APPROVED");
        assertThat(tickets.pendingForReviewer(ACCOUNT.domainId(), REVIEWER, true)).isEmpty();
        assertThat(tickets.submittedBy(ACCOUNT.domainId(), OWNER.id())).singleElement()
            .satisfies(ticket -> assertThat(ticket.status()).isEqualTo(TicketStatus.APPROVED));
    }
}
