package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import com.yuzhi.dts.platform.service.modeling.imports.classification.ModelImportSourceClassificationService;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
class ModelSpecImportSourceClassificationResourceTest {
    @Test void endpointRequiresTheSameMaintainerRoleAsOtherImportOperations() throws Exception {
        var method=ModelSpecImportResource.class.getMethod("sourceClassifications",ModelSpecImportResource.SourceClassificationRequest.class);
        assertThat(method.getAnnotation(PreAuthorize.class).value()).contains("CATALOG_MAINTAINERS");
    }
    @Test void forwardsOnlyPlanAndBindingIdentitiesToTheAuthorizedReadService() {
        var service=mock(ModelImportSourceClassificationService.class);
        var resource=new ModelSpecImportResource(mock(ModelSpecImportPreviewService.class),mock(ModelSpecImportPreviewRequestParser.class),
                        mock(ModelSpecImportPreviewAudit.class),mock(ModelSpecImportPreviewAdmissionGate.class));
        resource.setSourceClassifications(service);
        UUID plan=UUID.randomUUID(),binding=UUID.randomUUID();
        when(service.inspect(plan,List.of(binding))).thenReturn(List.of());
        resource.sourceClassifications(new ModelSpecImportResource.SourceClassificationRequest(plan,List.of(binding)));
        verify(service).inspect(plan,List.of(binding));
    }
}
