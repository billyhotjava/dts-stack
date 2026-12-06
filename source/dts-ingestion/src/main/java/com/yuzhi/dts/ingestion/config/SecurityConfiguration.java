package com.yuzhi.dts.ingestion.config;

import com.yuzhi.dts.ingestion.security.ServiceDependencyAuthenticationFilter;
import com.yuzhi.dts.ingestion.service.audit.IngestionHttpAuditForwarderService;
import com.yuzhi.dts.ingestion.web.filter.IngestionAuditLoggingFilter;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.servlet.util.matcher.MvcRequestMatcher;
import org.springframework.web.servlet.handler.HandlerMappingIntrospector;

@Configuration
@EnableMethodSecurity(securedEnabled = true)
public class SecurityConfiguration {

    @Bean
    public IngestionAuditLoggingFilter ingestionAuditLoggingFilter(
        ObjectProvider<IngestionHttpAuditForwarderService> forwarderProvider
    ) {
        return new IngestionAuditLoggingFilter(forwarderProvider);
    }

    @Bean
    public FilterRegistrationBean<IngestionAuditLoggingFilter> ingestionAuditLoggingFilterRegistration(
        IngestionAuditLoggingFilter filter
    ) {
        FilterRegistrationBean<IngestionAuditLoggingFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    public SecurityFilterChain filterChain(
        HttpSecurity http,
        MvcRequestMatcher.Builder mvc,
        ServiceDependencyAuthenticationFilter serviceDependencyAuthenticationFilter,
        IngestionAuditLoggingFilter ingestionAuditLoggingFilter
    )
        throws Exception {
        http
            .csrf(csrf -> csrf.disable())
            .authorizeHttpRequests(authz ->
                authz
                    .requestMatchers(mvc.pattern("/management/health")).permitAll()
                    .requestMatchers(mvc.pattern("/management/health/**")).permitAll()
                    .requestMatchers(mvc.pattern("/management/info")).permitAll()
                    .requestMatchers(mvc.pattern("/api/**")).authenticated()
                    .anyRequest().permitAll()
            )
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
        http.addFilterBefore(serviceDependencyAuthenticationFilter, AnonymousAuthenticationFilter.class);
        http.addFilterBefore(ingestionAuditLoggingFilter, ServiceDependencyAuthenticationFilter.class);
        return http.build();
    }

    @Bean
    MvcRequestMatcher.Builder mvc(HandlerMappingIntrospector introspector) {
        return new MvcRequestMatcher.Builder(introspector);
    }

    @Bean
    ServiceDependencyAuthenticationFilter serviceDependencyAuthenticationFilter(IngestionProperties properties) {
        return new ServiceDependencyAuthenticationFilter(properties);
    }
}
