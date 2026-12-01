package com.yuzhi.dts.admin.service.audit;

/** Request-local acknowledgement shared by domain auditing and the administrative fallback. */
public final class AdminAuditRequestState {
    public static final String RECORDED_RESULT = "dts.admin.audit.recorded-result";
    public static final String BUSINESS_FAILURE = "dts.admin.audit.business-failure";
    public static final String BUSINESS_FAILURE_MESSAGE = "dts.admin.audit.business-failure-message";
    private AdminAuditRequestState() {}
}
