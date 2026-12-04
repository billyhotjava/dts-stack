package com.yuzhi.dts.platform.service.security.backup;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.domain.security.SecurityBackupPlan;
import com.yuzhi.dts.platform.domain.security.SecurityBackupRun;
import com.yuzhi.dts.platform.repository.security.SecurityBackupPlanRepository;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SecurityBackupSchedulerTest {

    private SecurityBackupPlanRepository planRepo;
    private SecurityBackupService backupService;
    private SecurityBackupScheduler scheduler;
    private SecurityBackupPlan plan;

    @BeforeEach
    void setUp() {
        planRepo = mock(SecurityBackupPlanRepository.class);
        backupService = mock(SecurityBackupService.class);
        scheduler = new SecurityBackupScheduler(planRepo, backupService);
        plan = new SecurityBackupPlan();
        plan.setId(UUID.randomUUID());
        plan.setTargetKey("pg");
        plan.setCronExpression("* * * * *");
        plan.setLastTriggeredAt(Instant.now().minusSeconds(3600));
        when(planRepo.findAll()).thenReturn(List.of(plan));
        SecurityBackupRun run = new SecurityBackupRun();
        run.setResult("SUCCESS");
        when(backupService.triggerPlan(any(), any())).thenReturn(run);
    }

    @Test
    void duePlanRunsOnceItIsClaimed() {
        when(planRepo.claimScheduledRun(eq(plan.getId()), eq(plan.getLastTriggeredAt()), any())).thenReturn(1);

        scheduler.pollDuePlans();

        verify(backupService).triggerPlan(plan.getId(), "scheduler");
    }

    @Test
    void duePlanClaimedByAnotherPollerIsNotRunAgain() {
        when(planRepo.claimScheduledRun(eq(plan.getId()), eq(plan.getLastTriggeredAt()), any())).thenReturn(0);

        scheduler.pollDuePlans();

        verify(backupService, never()).triggerPlan(any(), any());
    }

    @Test
    void neverTriggeredPlanUsesFirstClaim() {
        plan.setLastTriggeredAt(null);
        plan.setLastRunAt(Instant.now().minusSeconds(3600));
        when(planRepo.claimFirstScheduledRun(eq(plan.getId()), any())).thenReturn(1);

        scheduler.pollDuePlans();

        verify(planRepo, never()).claimScheduledRun(any(), any(), any());
        verify(backupService).triggerPlan(plan.getId(), "scheduler");
    }
}
