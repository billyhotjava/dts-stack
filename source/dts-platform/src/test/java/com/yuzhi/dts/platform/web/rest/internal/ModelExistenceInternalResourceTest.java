package com.yuzhi.dts.platform.web.rest.internal;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ModelExistenceInternalResourceTest {
    @Test void returnsOnlyRequestedHeadsInTheServerTenantAndRejectsAnEmptyScope() throws Exception {
        UUID gone=UUID.randomUUID(),present=UUID.randomUUID();
        var models=mock(ModelSpecRepository.class);
        when(models.existingIds("tenant",List.of(gone,present))).thenReturn(Set.of(present));
        when(models.existingIds("tenant",List.of(gone))).thenReturn(Set.of());
        var mvc=MockMvcBuilders.standaloneSetup(new ModelExistenceInternalResource(models,"tenant")).build();
        mvc.perform(post("/api/internal/modeling/model-specs/existence").contentType(MediaType.APPLICATION_JSON)
            .content("{\"modelSpecIds\":[\""+gone+"\",\""+present+"\"]}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data[0]").value(present.toString()));
        mvc.perform(post("/api/internal/modeling/model-specs/existence").contentType(MediaType.APPLICATION_JSON)
            .content("{\"modelSpecIds\":[\""+gone+"\"]}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data").isArray()).andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(post("/api/internal/modeling/model-specs/existence").contentType(MediaType.APPLICATION_JSON).content("{\"modelSpecIds\":[]}"))
            .andExpect(status().isBadRequest());
        verify(models).existingIds("tenant",List.of(gone,present));
        verify(models).existingIds("tenant",List.of(gone));
        verifyNoMoreInteractions(models);
    }
}
