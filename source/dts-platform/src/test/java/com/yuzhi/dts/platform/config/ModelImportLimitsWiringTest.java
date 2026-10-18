package com.yuzhi.dts.platform.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits.Limit;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtModelArchiveInspectService;
import com.yuzhi.dts.platform.service.modeling.imports.converter.SafeZipExtractor;
import com.yuzhi.dts.platform.web.filter.ModelArchiveUploadLimitFilter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Guards constructor selection and property binding of the configurable import limits (S106 F4-T04). */
class ModelImportLimitsWiringTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
        .withBean(ObjectMapper.class)
        .withUserConfiguration(ModelImportLimitsProperties.class)
        .withBean(SafeZipExtractor.class)
        .withBean(DbtModelArchiveInspectService.class)
        .withBean(ModelArchiveUploadLimitFilter.class);

    @Test
    void bindsConfiguredLimitsIntoTheImportBeans() {
        runner
            .withPropertyValues(
                "dts.modeling.import.limits.graph-nodes=900",
                "dts.modeling.import.limits.archive-bytes=67108864"
            )
            .run(context -> {
                assertThat(context).hasNotFailed();
                ModelImportLimits limits = context.getBean(ModelImportLimits.class);
                assertThat(limits.count(Limit.GRAPH_NODES)).isEqualTo(900);
                assertThat(context.getBean(SafeZipExtractor.class).maxArchiveBytes()).isEqualTo(64L * 1024 * 1024);
                assertThat(context).hasSingleBean(DbtModelArchiveInspectService.class);
                assertThat(context).hasSingleBean(ModelArchiveUploadLimitFilter.class);
            });
    }

    @Test
    void startsWithDefaultsWhenAConfiguredValueExceedsTheHardCap() {
        runner
            .withPropertyValues("dts.modeling.import.limits.graph-nodes=999999")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(ModelImportLimits.class).count(Limit.GRAPH_NODES)).isEqualTo(8_000);
            });
    }

    @Test
    void uploadFilterStartsInWebSlicesThatHaveNoImportLimitsBean() {
        new ApplicationContextRunner()
            .withBean(ObjectMapper.class)
            .withBean(ModelArchiveUploadLimitFilter.class)
            .run(context -> assertThat(context).hasNotFailed().hasSingleBean(ModelArchiveUploadLimitFilter.class));
    }
}
