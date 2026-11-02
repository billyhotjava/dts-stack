package com.yuzhi.dts.platform.service.audit;

public final class AuditRequestContext {
    private static final ThreadLocal<Boolean> DOMAIN_AUDITED = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final ThreadLocal<String> DOMAIN_RESULT = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> HTTP_FALLBACK_REQUESTED = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private AuditRequestContext() {}

    public static void clear() {
        DOMAIN_AUDITED.set(Boolean.FALSE);
        DOMAIN_RESULT.remove();
        HTTP_FALLBACK_REQUESTED.set(Boolean.FALSE);
    }

    public static void markDomainAudit() {
        markDomainAudit("SUCCESS");
    }

    public static void markDomainAudit(String result) {
        DOMAIN_AUDITED.set(Boolean.TRUE);
        DOMAIN_RESULT.set(result);
    }

    public static boolean wasDomainAudited(String result) {
        return wasDomainAudited() && (java.util.Objects.equals(result, DOMAIN_RESULT.get())
            || ("SUCCESS".equals(result) && "PENDING".equals(DOMAIN_RESULT.get())));
    }

    public static boolean wasDomainAudited() {
        Boolean v = DOMAIN_AUDITED.get();
        return Boolean.TRUE.equals(v);
    }

    public static void requestHttpFallback() {
        HTTP_FALLBACK_REQUESTED.set(Boolean.TRUE);
    }

    public static boolean consumeHttpFallbackRequest() {
        boolean requested = Boolean.TRUE.equals(HTTP_FALLBACK_REQUESTED.get());
        HTTP_FALLBACK_REQUESTED.set(Boolean.FALSE);
        return requested;
    }
}
