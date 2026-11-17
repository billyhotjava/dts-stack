package com.yuzhi.dts.ingestion.web.rest;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

class OdsObservationResourceSecurityTest {
    private AnnotationConfigApplicationContext context;
    private OdsObservationResource resource;
    @BeforeEach void prepare() {
        context=new AnnotationConfigApplicationContext(SecurityConfig.class);
        resource=context.getBean(OdsObservationResource.class);
    }
    @AfterEach void cleanup() {
        SecurityContextHolder.clearContext();context.close();
    }
    private void authenticate(String authority) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            "caller","",List.of(new SimpleGrantedAuthority(authority))));
    }
    private OdsObservationResource.Request invalidScope() {
        return new OdsObservationResource.Request(List.of(new OdsObservationResource.Scope(UUID.randomUUID(),UUID.randomUUID(),null,null)));
    }
    @ParameterizedTest
    @ValueSource(strings={"ROLE_USER","ROLE_OP_ADMIN","ROLE_SERVICE_DTS_AIRFLOW"})
    void rejectsOtherCallersBeforeReadingAnyObservations(String authority) {
        authenticate(authority);
        assertThatThrownBy(()->resource.observations(invalidScope())).isInstanceOf(AccessDeniedException.class);
    }
    @Test void platformServiceReachesScopeValidation() {
        authenticate("ROLE_SERVICE_DTS_PLATFORM");
        assertThatThrownBy(()->resource.observations(invalidScope())).isInstanceOf(ResponseStatusException.class);
    }
    @Configuration
    @EnableMethodSecurity
    static class SecurityConfig {
        @Bean OdsObservationResource observations() { return new OdsObservationResource(mock(JdbcTemplate.class),new ObjectMapper()); }
    }
}
