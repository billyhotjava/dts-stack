package com.yuzhi.dts.analytics.web.support;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class PlatformContextTest {

    @Test
    void from_accepts_platform_forward_auth_header_names() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-DTS-Dept-Code", "1501");
        request.addHeader("X-DTS-Personnel-Level", "GENERAL");
        request.addHeader("X-DTS-Roles", "ROLE_PTR_DEMO, ROLE_OTHER");

        PlatformContext context = PlatformContext.from(request);

        assertThat(context.dept()).isEqualTo("1501");
        assertThat(context.classification()).isEqualTo("SECRET");
        assertThat(context.rolesList()).containsExactly("ROLE_PTR_DEMO", "ROLE_OTHER");
    }

    @Test
    void spoofed_classification_header_is_ignored_in_favor_of_personnel_level() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-DTS-Classification", "CONFIDENTIAL");
        request.addHeader("X-DTS-Personnel-Level", "GENERAL");

        PlatformContext context = PlatformContext.from(request);

        assertThat(context.classification()).isEqualTo("SECRET");
    }

    @Test
    void classification_header_alone_is_ignored_and_returns_null() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-DTS-Classification", "CONFIDENTIAL");

        PlatformContext context = PlatformContext.from(request);

        assertThat(context.classification()).isNull();
    }

    @Test
    void canonical_dept_code_header_takes_precedence_over_legacy_dept_header() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-DTS-Dept", "SPOOFED_DEPT");
        request.addHeader("X-DTS-Dept-Code", "D01");

        PlatformContext context = PlatformContext.from(request);

        assertThat(context.dept()).isEqualTo("D01");
    }
}
