package com.yuzhi.dts.platform.web.rest;

import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The old public data API entry ({@code /openapi/<code>} with personal tokens). Sprint110 F6 D3: stopped outright; data
 * APIs are now called through dts-dataservice with an external application token.
 */
@RestController
@RequestMapping("/openapi")
public class OpenApiResource {

    static final String GONE_MESSAGE =
        "该入口已停用。请在“共享交换 → 外部应用”登记应用并发放令牌，改用 /openapi/data/v1/<编码>";

    @RequestMapping("/**")
    public ResponseEntity<Map<String, Object>> gone() {
        return ResponseEntity.status(HttpStatus.GONE).body(
            Map.of("status", "ERROR", "code", "ENTRY_RETIRED", "message", GONE_MESSAGE)
        );
    }
}
