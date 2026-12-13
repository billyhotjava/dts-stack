package com.yuzhi.dts.admin.service.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.admin.domain.AdminWorkflowTemplate;
import com.yuzhi.dts.admin.repository.AdminWorkflowStepRepository;
import com.yuzhi.dts.admin.repository.AdminWorkflowTemplateRepository;
import com.yuzhi.dts.admin.service.workflow.AdminWorkflowConfigService.UpsertWorkflowTemplatePayload;
import com.yuzhi.dts.admin.service.workflow.AdminWorkflowConfigService.WorkflowStepDto;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AdminWorkflowConfigServiceTest {
    private final AdminWorkflowTemplateRepository templates = mock(AdminWorkflowTemplateRepository.class);
    private final AdminWorkflowStepRepository steps = mock(AdminWorkflowStepRepository.class);
    private final AdminWorkflowConfigService service = new AdminWorkflowConfigService(templates, steps);

    @Test
    void removingTheLastStepKeepsTheEnabledTemplateAndClearsItsNodes() {
        var template = new AdminWorkflowTemplate();
        template.setId(UUID.randomUUID());
        when(templates.findById(template.getId())).thenReturn(Optional.of(template));
        var result = service.update(template.getId(), payload(List.of()));
        assertThat(result.enabled()).isTrue();
        assertThat(result.steps()).isEmpty();
        verify(steps).deleteByTemplateId(template.getId());
        verify(steps, never()).saveAll(anyList());
    }

    @Test
    void malformedAndUnsupportedNodesCannotSilentlyTurnIntoAutomaticApproval() {
        var step = new WorkflowStepDto(1, "ROLE_INST_LEADER", false);
        assertThatThrownBy(() -> service.create(payload(List.of(new WorkflowStepDto(1, " ", false)))))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create(payload(List.of(step, step)))).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(templates, steps);
    }

    private UpsertWorkflowTemplatePayload payload(List<WorkflowStepDto> steps) {
        return new UpsertWorkflowTemplatePayload("METADATA_CHANGE", "元数据变更", true, 1, "ANY", null, null, steps);
    }
}
