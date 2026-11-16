package com.yuzhi.dts.platform.service.modeling;

/** Executor safety ceilings. These do not prove an input range or a scan-cost estimate. */
public record ModelExecutionBudget(int timeoutSeconds, int threads) {

    public ModelExecutionBudget {
        if (timeoutSeconds < 1 || timeoutSeconds > 86400) {
            throw new IllegalArgumentException("Execution timeout must be between 1 and 86400 seconds");
        }
        if (threads < 1 || threads > 32) {
            throw new IllegalArgumentException("Execution threads must be between 1 and 32");
        }
    }

    public static ModelExecutionBudget defaults() {
        return new ModelExecutionBudget(3600, 4);
    }
}
