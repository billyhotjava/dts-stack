package com.yuzhi.dts.platform.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.directory.MdmDirectoryPullClient;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.FileSystemResource;

/**
 * Verifies Sprint 113 P0 startup blockers remain permanently closed:
 * 1) production src/main/resources/config/application.yml loads via Spring Boot YamlPropertySourceLoader with zero DuplicateKeyException;
 * 2) dts.modeling.publication.quality-bypass and dts.platform.governance.relaxed default to false;
 * 3) MdmDirectoryPullClient instantiates cleanly via Spring DI in both disabled and enabled modes.
 */
class PlatformYamlAndStartupContractTest {

    @Test
    void applicationYamlLoadsCleanlyAndBindsStrictSecurityDefaults() throws Exception {
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        List<PropertySource<?>> sources = loader.load("application", new FileSystemResource("src/main/resources/config/application.yml"));
        assertThat(sources).isNotEmpty();

        StandardEnvironment env = new StandardEnvironment();
        for (PropertySource<?> ps : sources) {
            env.getPropertySources().addLast(ps);
        }

        assertThat(env.getProperty("dts.modeling.publication.quality-bypass", Boolean.class)).isFalse();
        assertThat(env.getProperty("dts.platform.governance.relaxed", Boolean.class)).isFalse();
        assertThat(env.getProperty("dts.platform.modeling.default-tenant-id")).isEqualTo("default");
    }

    @Test
    void mdmDirectoryPullClientInstantiatesInSpringContextDefaultAndEnabledModes() {
        for (String baseUrl : List.of("", "http://dts-mdm:8089")) {
            try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext()) {
                ctx.getEnvironment().getPropertySources().addFirst(
                    new MapPropertySource("test", Map.of("dts.mdm.base-url", baseUrl, "dts.mdm.service-token", "tok"))
                );
                ctx.registerBean(AdminDirectoryGateway.class, () -> mock(AdminDirectoryGateway.class));
                ctx.registerBean(ObjectMapper.class, () -> new ObjectMapper());
                ctx.register(MdmDirectoryPullClient.class);
                ctx.refresh();

                MdmDirectoryPullClient bean = ctx.getBean(MdmDirectoryPullClient.class);
                assertThat(bean.isStandaloneMdmEnabled()).isEqualTo(!baseUrl.isEmpty());
            }
        }
    }
}
