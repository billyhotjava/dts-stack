package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.DimensionDefinitionApplicationService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import org.junit.jupiter.api.Test;

class DimensionDefinitionReservedIdempotencyBoundaryTest {

    @Test
    void rejectsTheInternalCompositeIdempotencyNamespaceBeforeCallingThePublicService() throws Exception {
        DimensionDefinitionApplicationService service = mock(DimensionDefinitionApplicationService.class);
        DimensionDefinitionResource resource = new DimensionDefinitionResource(
            service,
            new ObjectMapper().findAndRegisterModules(),
            mock(WarehousePlanActorProvider.class),
            "server-tenant"
        );

        org.assertj.core.api.Assertions.assertThat(resource.create(new ObjectMapper().createObjectNode()).getStatusCode().value())
            .isEqualTo(410);
        verifyNoInteractions(service);
    }
}
