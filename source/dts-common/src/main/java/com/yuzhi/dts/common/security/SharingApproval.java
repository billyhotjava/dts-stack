package com.yuzhi.dts.common.security;

import java.util.UUID;
import java.util.function.Consumer;

/** Shared decision point for external sharing. The first implementation records the decision synchronously. */
public class SharingApproval {
    public enum Action { PUBLISH, CHANGE_MEMBERS, GRANT }
    public record Request(Action action, UUID productId, String actor, Object change) {}

    public void authorize(Request request, Consumer<Request> audit) {
        audit.accept(request);
    }
}
