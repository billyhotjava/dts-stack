package com.yuzhi.dts.platform.service.modeling;

import java.util.Objects;
import java.util.UUID;

/** Package-private entry: only the authenticated deployed-binding execution path opens this scope. */
final class ModelingSystemExecution {
    private static final ThreadLocal<Binding> CURRENT = new ThreadLocal<>();
    private ModelingSystemExecution() {}
    static boolean permits(String tenant, UUID plan) {
        Binding binding = CURRENT.get();
        return binding != null && Objects.equals(binding.tenant(), tenant) && Objects.equals(binding.plan(), plan);
    }
    static com.yuzhi.dts.platform.security.modeling.ModelingIdentityService.Scope open(String tenant, UUID plan) {
        Binding previous = CURRENT.get(); CURRENT.set(new Binding(tenant, plan, java.util.Set.of()));
        return () -> { if (previous == null) CURRENT.remove(); else CURRENT.set(previous); };
    }
    static boolean active() { return CURRENT.get() != null; }
    static boolean permitsInput(long taskId) {
        Binding binding = CURRENT.get();
        return binding != null && binding.inputTasks().contains(taskId);
    }
    static com.yuzhi.dts.platform.security.modeling.ModelingIdentityService.Scope inputs(String tenant, UUID plan, java.util.Set<Long> taskIds) {
        if (!permits(tenant, plan) || taskIds.stream().anyMatch(id -> id == null || id < 1)) {
            throw new ModelSpecException("MODEL_RUN_INPUT_FACTS_FORBIDDEN", "定时运行输入授权范围无效", ModelSpecException.Kind.FORBIDDEN);
        }
        Binding previous = CURRENT.get();
        CURRENT.set(new Binding(tenant, plan, java.util.Set.copyOf(taskIds)));
        return () -> CURRENT.set(previous);
    }
    private record Binding(String tenant, UUID plan, java.util.Set<Long> inputTasks) {}
}
