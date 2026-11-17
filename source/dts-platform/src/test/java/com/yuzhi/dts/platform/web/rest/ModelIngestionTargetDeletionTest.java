package com.yuzhi.dts.platform.web.rest;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.yuzhi.dts.platform.service.modeling.ModelIngestionTargetService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ModelIngestionTargetDeletionTest {
    @Test void serviceValidationReportsADeletedModelAsMissing() throws Exception {
        var service=mock(ModelIngestionTargetService.class);
        when(service.validateForExecution(eq("default"),any())).thenThrow(
            new ModelSpecException("MODEL_SPEC_NOT_FOUND","ModelSpec not found",ModelSpecException.Kind.NOT_FOUND));
        var mvc=MockMvcBuilders.standaloneSetup(new ModelIngestionTargetResource(service,mock(WarehousePlanActorProvider.class),"default")).build();
        mvc.perform(post("/api/internal/modeling/ingestion-targets/validate").contentType(MediaType.APPLICATION_JSON).content("{\"schemaVersion\":1}"))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MODEL_INGESTION_TARGET_NOT_FOUND"));
    }
}
