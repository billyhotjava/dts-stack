package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.jdbc.core.JdbcTemplate;

class ModelSpecImportPreviewJobServiceSpringTest {

    @Test
    void springCreatesThePreviewJobServiceWithItsProductionConstructor() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class));
            context.registerBean(ModelingIdentityService.class, () -> mock(ModelingIdentityService.class));
            context.registerBean(WarehousePlanActorProvider.class, () -> mock(WarehousePlanActorProvider.class));
            context.registerBean(
                ModelSpecImportPreviewJobService.PREVIEW_EXECUTOR,
                AsyncTaskExecutor.class,
                () -> mock(AsyncTaskExecutor.class)
            );
            context.register(ModelSpecImportPreviewJobService.class);

            context.refresh();

            assertThat(context.getBean(ModelSpecImportPreviewJobService.class)).isNotNull();
        }
    }
}
