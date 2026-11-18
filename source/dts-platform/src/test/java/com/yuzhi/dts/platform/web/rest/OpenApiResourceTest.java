package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Sprint110 F6 D3: the old personal-token entry is stopped and points to the new address. */
class OpenApiResourceTest {

    @Test
    void oldEntryAnswersGoneWithTheNewAddress() {
        var response = new OpenApiResource().gone();

        assertThat(response.getStatusCode().value()).isEqualTo(410);
        assertThat(response.getBody()).containsEntry("code", "ENTRY_RETIRED");
        assertThat(String.valueOf(response.getBody().get("message"))).contains("/openapi/data/v1/");
    }
}
