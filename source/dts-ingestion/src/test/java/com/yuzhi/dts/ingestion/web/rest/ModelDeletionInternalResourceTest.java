package com.yuzhi.dts.ingestion.web.rest;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.yuzhi.dts.ingestion.service.etl.DeletedModelTaskCleanupWorker;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ModelDeletionInternalResourceTest {
    @Test void acknowledgesADurableNoticeWithoutPurgingInTheRequest() throws Exception {
        var worker=mock(DeletedModelTaskCleanupWorker.class);UUID id=UUID.randomUUID();
        var mvc=MockMvcBuilders.standaloneSetup(new ModelDeletionInternalResource(worker)).build();
        mvc.perform(post("/api/ingestion/internal/model-deletions").contentType(MediaType.APPLICATION_JSON).content("{\"modelSpecId\":\""+id+"\"}"))
            .andExpect(status().isAccepted());
        mvc.perform(post("/api/ingestion/internal/model-deletions").contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isBadRequest());
        verify(worker).modelDeleted(id);
        verifyNoMoreInteractions(worker);
    }
}
