package com.yuzhi.dts.platform.service.mdm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.yuzhi.dts.platform.config.PlatformOutboundAdminProperties;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayTransport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;

class MdmDirectoryReferencesTest {

    @Test
    void identifiesTheConfiguredReferenceFieldInValidationFailures() {
        var admin = mock(AdminGatewayTransport.class);
        var references = new MdmDirectoryReferences(admin, mock(PlatformOutboundAdminProperties.class));
        var catalog = JsonNodeFactory.instance.objectNode().put("currentVersion", 1);
        catalog.putArray("versions").addObject().put("version", 1).putObject("definition").putArray("fields")
            .addObject().put("code", "owner_unit").put("reference", "ORGANIZATION");
        var values = JsonNodeFactory.instance.objectNode().put("owner_unit", true);

        assertThatThrownBy(() -> references.validate(values, catalog)).isInstanceOfSatisfying(ErrorResponseException.class, error -> {
            assertThat(error.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
            assertThat(error.getBody().getProperties()).containsEntry("code", "MDM_RECORD_REFERENCE_INVALID").containsEntry("field", "owner_unit");
        });
        verifyNoInteractions(admin);
    }
}
