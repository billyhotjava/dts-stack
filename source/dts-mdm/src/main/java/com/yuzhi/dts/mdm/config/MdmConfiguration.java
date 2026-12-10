package com.yuzhi.dts.mdm.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.mdm.security.ServiceTokenAuthFilter;
import java.time.Clock;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

@Configuration
public class MdmConfiguration {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    FilterRegistrationBean<ServiceTokenAuthFilter> serviceTokenAuthFilter(
        MdmProperties properties, ObjectMapper objectMapper, MdmSnapshotProperties snapshots
    ) {
        FilterRegistrationBean<ServiceTokenAuthFilter> registration = new FilterRegistrationBean<>(
            new ServiceTokenAuthFilter(properties, objectMapper, snapshots)
        );
        registration.addUrlPatterns("/api/internal/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }
}
