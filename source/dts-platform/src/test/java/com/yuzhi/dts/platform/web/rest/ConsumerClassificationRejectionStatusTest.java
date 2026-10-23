package com.yuzhi.dts.platform.web.rest;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.yuzhi.dts.platform.service.catalog.CatalogClassificationException;
import com.yuzhi.dts.platform.service.catalog.CatalogConsumerClassificationService;
import com.yuzhi.dts.platform.service.catalog.ConsumerSqlSourceResolver;
import com.yuzhi.dts.platform.web.rest.catalog.CatalogConsumerClassificationResource;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ConsumerClassificationRejectionStatusTest {

    @Test
    void unclassifiedUpstreamIsAnUnprocessableAnswerWithItsCode() throws Exception {
        var service = mock(CatalogConsumerClassificationService.class);
        when(service.derive(any())).thenThrow(new CatalogClassificationException(
            "CONSUMER_CLASSIFICATION_SOURCE_MISSING",
            "Consumer source classification is missing or pending: ASSET/source:a/schema:public/table:t"
        ));
        MockMvc mvc = MockMvcBuilders
            .standaloneSetup(new CatalogConsumerClassificationResource(service, mock(ConsumerSqlSourceResolver.class)))
            .setControllerAdvice(new IngestionClassificationExceptionHandler())
            .build();

        mvc.perform(post("/api/catalog/classifications/consumers/derive")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"consumerType\":\"SCREEN\",\"consumerKey\":\"screen:1\",\"upstreams\":[]}"))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("CONSUMER_CLASSIFICATION_SOURCE_MISSING"))
            .andExpect(jsonPath("$.message").value("Consumer source classification is missing or pending: ASSET/source:a/schema:public/table:t"));
    }
}
