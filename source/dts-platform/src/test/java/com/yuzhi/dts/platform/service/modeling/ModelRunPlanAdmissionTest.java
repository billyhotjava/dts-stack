package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelRunPlanAdmissionTest {
    @Test
    void scheduledRetryUsesTheAlreadyConsumedGroupWithoutReadingItsChangedBindingScope() {
        var plans = mock(ModelRunPlanRepository.class);
        var runs = mock(PlanOperationalRunRepository.class);
        var approved = mock(ModelRunPlanContract.View.class);
        UUID plan = UUID.randomUUID(), planDocument = UUID.randomUUID(), admittedGroup = UUID.randomUUID();
        when(approved.planId()).thenReturn(plan);
        when(approved.id()).thenReturn(planDocument);
        when(approved.checksum()).thenReturn("a".repeat(64));
        when(approved.consumedRunGroupId()).thenReturn(admittedGroup);
        when(plans.lock("tenant", plan, planDocument)).thenReturn(approved);
        var admission = new ModelRunPlanAdmission(plans, runs);

        admission.consumeScheduled("tenant", approved, admittedGroup, Instant.now());
        assertThatThrownBy(() -> admission.consumeScheduled("tenant", approved, UUID.randomUUID(), Instant.now()))
            .isInstanceOfSatisfying(ModelSpecException.class,
                failure -> assertThat(failure.code()).isEqualTo("MODEL_RUN_PLAN_STALE"));

        verify(plans, times(2)).lock("tenant", plan, planDocument);
        verifyNoMoreInteractions(plans);
        verifyNoInteractions(runs);
    }
}
