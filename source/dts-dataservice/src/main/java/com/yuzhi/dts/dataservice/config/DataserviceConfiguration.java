package com.yuzhi.dts.dataservice.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.dataservice.access.AccessCache;
import com.yuzhi.dts.dataservice.access.AppRateLimiter;
import com.yuzhi.dts.dataservice.access.CallCounter;
import com.yuzhi.dts.dataservice.access.OpenApiAccessFilter;
import com.yuzhi.dts.dataservice.audit.AuditEventWriter;
import com.yuzhi.dts.dataservice.web.ManagementAuthFilter;
import java.net.http.HttpClient;
import java.time.Clock;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
public class DataserviceConfiguration {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** E2: every outbound call to dts-admin has connect and read timeouts. */
    @Bean
    RestClient adminRestClient(DataserviceProperties properties) {
        DataserviceProperties.Admin admin = properties.getAdmin();
        HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(admin.getConnectTimeout())
            .followRedirects(HttpClient.Redirect.NEVER)
            .version(HttpClient.Version.HTTP_1_1)
            .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(admin.getReadTimeout());
        String base = admin.getBaseUrl() == null ? "" : admin.getBaseUrl().trim().replaceAll("/+$", "");
        return RestClient.builder().baseUrl(base).requestFactory(factory).build();
    }

    /** V225-F6: optional State-Pull client for standalone dts-mdm (never performs startup I/O). */
    @Bean("mdmRestClient")
    RestClient mdmRestClient(MdmClientProperties mdmProperties) {
        HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(mdmProperties.getConnectTimeout())
            .followRedirects(HttpClient.Redirect.NEVER)
            .version(HttpClient.Version.HTTP_1_1)
            .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(mdmProperties.getReadTimeout());
        RestClient.Builder builder = RestClient.builder().requestFactory(factory);
        if (mdmProperties.hasBaseUrl()) {
            builder.baseUrl(mdmProperties.normalizedBaseUrl());
        }
        return builder.build();
    }

    /** Sprint110 F6: data API queries forwarded to dts-platform, with connect and read timeouts (E2). */
    @Bean
    RestClient platformRestClient(DataserviceProperties properties) {
        DataserviceProperties.Platform platform = properties.getPlatform();
        HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(platform.getConnectTimeout())
            .followRedirects(HttpClient.Redirect.NEVER)
            .version(HttpClient.Version.HTTP_1_1)
            .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(platform.getReadTimeout());
        String base = platform.getBaseUrl() == null ? "" : platform.getBaseUrl().trim().replaceAll("/+$", "");
        return RestClient.builder().baseUrl(base).requestFactory(factory).build();
    }

    @Bean
    FilterRegistrationBean<OpenApiAccessFilter> openApiAccessFilter(
        AccessCache accessCache,
        AppRateLimiter rateLimiter,
        CallCounter callCounter,
        AuditEventWriter auditWriter,
        ObjectMapper objectMapper,
        Clock clock
    ) {
        FilterRegistrationBean<OpenApiAccessFilter> registration = new FilterRegistrationBean<>(
            new OpenApiAccessFilter(accessCache, rateLimiter, callCounter, auditWriter, objectMapper, clock)
        );
        registration.addUrlPatterns("/openapi/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }

    @Bean
    FilterRegistrationBean<ManagementAuthFilter> managementAuthFilter(ObjectMapper objectMapper) {
        FilterRegistrationBean<ManagementAuthFilter> registration = new FilterRegistrationBean<>(new ManagementAuthFilter(objectMapper));
        registration.addUrlPatterns("/api/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }
}
