package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class ForwardAuthResourceTest {

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void redirectsBiUiRequestsThroughPlatformLoginRelay() {
        ForwardAuthResource resource = new ForwardAuthResource("https://platform.example.com");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/forward-auth");
        request.addHeader("X-Forwarded-Uri", "/bi/screens/42/edit?tab=canvas");
        request.addHeader("X-Forwarded-Proto", "https");
        request.addHeader("X-Forwarded-Host", "platform.example.com");

        var response = resource.forwardAuth(null, request);

        assertThat(response.getStatusCode().value()).isEqualTo(302);
        assertThat(response.getHeaders().getFirst(HttpHeaders.LOCATION)).isEqualTo(
                "https://platform.example.com/auth/login?redirect=%2Fexternal-redirect%3Ftarget%3Dhttps%253A%252F%252Fplatform.example.com%252Fbi%252Fscreens%252F42%252Fedit%253Ftab%253Dcanvas"
                        + "#/auth/login?redirect=%2Fexternal-redirect%3Ftarget%3Dhttps%253A%252F%252Fplatform.example.com%252Fbi%252Fscreens%252F42%252Fedit%253Ftab%253Dcanvas"
        );
    }

    @Test
    void combinesBiPrefixAndUriWhenForwardAuthSeesStrippedUiPath() {
        ForwardAuthResource resource = new ForwardAuthResource("https://platform.example.com");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/forward-auth");
        request.addHeader("X-Forwarded-Prefix", "/bi");
        request.addHeader("X-Forwarded-Uri", "/screens/42/edit");
        request.addHeader("X-Forwarded-Proto", "https");
        request.addHeader("X-Forwarded-Host", "platform.example.com");

        var response = resource.forwardAuth(null, request);

        assertThat(response.getStatusCode().value()).isEqualTo(302);
        assertThat(response.getHeaders().getFirst(HttpHeaders.LOCATION)).isEqualTo(
                "https://platform.example.com/auth/login?redirect=%2Fexternal-redirect%3Ftarget%3Dhttps%253A%252F%252Fplatform.example.com%252Fbi%252Fscreens%252F42%252Fedit"
                        + "#/auth/login?redirect=%2Fexternal-redirect%3Ftarget%3Dhttps%253A%252F%252Fplatform.example.com%252Fbi%252Fscreens%252F42%252Fedit"
        );
    }

    @Test
    void keepsBiApiRequestsAsUnauthorizedResponses() {
        ForwardAuthResource resource = new ForwardAuthResource("https://platform.example.com");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/forward-auth");
        request.addHeader("X-Forwarded-Uri", "/bi/api/card/1/query");

        var response = resource.forwardAuth(null, request);

        assertThat(response.getStatusCode().value()).isEqualTo(401);
        assertThat(response.getHeaders().getFirst(HttpHeaders.LOCATION)).isNull();
    }

    @Test
    void keepsDataserviceManagementApiRequestsAsUnauthorizedResponses() {
        ForwardAuthResource resource = new ForwardAuthResource("https://platform.example.com");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/forward-auth");
        request.addHeader("X-Forwarded-Uri", "/dataservice/api/apps?page=0");

        var response = resource.forwardAuth(null, request);

        assertThat(response.getStatusCode().value()).isEqualTo(401);
        assertThat(response.getHeaders().getFirst(HttpHeaders.LOCATION)).isNull();
    }

    @Test
    void redirectsCrossDomainUiRequestsBackToPlatformLogin() {
        ForwardAuthResource resource = new ForwardAuthResource("https://bi.example.com");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/forward-auth");
        request.addHeader("X-Forwarded-Uri", "/explore/tables");
        request.addHeader("X-Forwarded-Proto", "https");
        request.addHeader("X-Forwarded-Host", "meta.example.com");

        var response = resource.forwardAuth(null, request);

        assertThat(response.getStatusCode().value()).isEqualTo(302);
        assertThat(response.getHeaders().getFirst(HttpHeaders.LOCATION)).isEqualTo(
                "https://bi.example.com/auth/login?redirect=%2Fexternal-redirect%3Ftarget%3Dhttps%253A%252F%252Fmeta.example.com%252Fexplore%252Ftables"
                        + "#/auth/login?redirect=%2Fexternal-redirect%3Ftarget%3Dhttps%253A%252F%252Fmeta.example.com%252Fexplore%252Ftables"
        );
    }

    @Test
    void keepsCrossDomainApiRequestsAsUnauthorizedResponses() {
        ForwardAuthResource resource = new ForwardAuthResource("https://bi.example.com");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/forward-auth");
        request.addHeader("X-Forwarded-Uri", "/api/v1/health-check");
        request.addHeader("X-Forwarded-Proto", "https");
        request.addHeader("X-Forwarded-Host", "flow.example.com");

        var response = resource.forwardAuth(null, request);

        assertThat(response.getStatusCode().value()).isEqualTo(401);
        assertThat(response.getHeaders().getFirst(HttpHeaders.LOCATION)).isNull();
    }

    @Test
    void emitsPersonnelLevelAndClearsClientClassificationAndDeptHeaders() {
        ForwardAuthResource resource = new ForwardAuthResource("https://platform.example.com");

        Jwt jwtWithLevel = new Jwt(
                "tok-with-level",
                Instant.now(),
                Instant.now().plusSeconds(300),
                Map.of("alg", "none"),
                Map.of(
                        "preferred_username", "alice",
                        "sub", "sub-alice",
                        "person_security_level", "GENERAL",
                        "roles", List.of("ROLE_EMPLOYEE")));
        var authWithLevel = new JwtAuthenticationToken(
                jwtWithLevel, List.of(new SimpleGrantedAuthority("ROLE_EMPLOYEE")), "alice");
        SecurityContextHolder.getContext().setAuthentication(authWithLevel);

        var respWithLevel = resource.forwardAuth(authWithLevel, new MockHttpServletRequest("GET", "/api/forward-auth"));
        assertThat(respWithLevel.getStatusCode().value()).isEqualTo(204);
        assertThat(respWithLevel.getHeaders().getFirst("X-DTS-Personnel-Level")).isEqualTo("GENERAL");
        assertThat(respWithLevel.getHeaders().getFirst("X-DTS-Classification")).isEmpty();
        assertThat(respWithLevel.getHeaders().getFirst("X-DTS-Dept")).isEmpty();

        Jwt jwtWithoutLevel = new Jwt(
                "tok-without-level",
                Instant.now(),
                Instant.now().plusSeconds(300),
                Map.of("alg", "none"),
                Map.of(
                        "preferred_username", "bob",
                        "sub", "sub-bob",
                        "roles", List.of("ROLE_EMPLOYEE")));
        var authWithoutLevel = new JwtAuthenticationToken(
                jwtWithoutLevel, List.of(new SimpleGrantedAuthority("ROLE_EMPLOYEE")), "bob");
        SecurityContextHolder.getContext().setAuthentication(authWithoutLevel);

        var respWithoutLevel = resource.forwardAuth(authWithoutLevel, new MockHttpServletRequest("GET", "/api/forward-auth"));
        assertThat(respWithoutLevel.getStatusCode().value()).isEqualTo(204);
        assertThat(respWithoutLevel.getHeaders().get("X-DTS-Personnel-Level")).containsExactly("");
        assertThat(respWithoutLevel.getHeaders().get("X-DTS-Classification")).containsExactly("");
        assertThat(respWithoutLevel.getHeaders().get("X-DTS-Dept")).containsExactly("");
    }
}
