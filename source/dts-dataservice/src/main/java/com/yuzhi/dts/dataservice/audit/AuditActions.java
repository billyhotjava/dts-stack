package com.yuzhi.dts.dataservice.audit;

/**
 * Audit actions registered in the dts-admin catalog under source system {@code dataservice}
 * (F1/T03, D2). Codes must stay in sync with the admin changelog and audit-action-catalog.json.
 */
public enum AuditActions {
    OPEN_MDM_QUERY("第三方调用主数据接口", "QUERY"),
    OPEN_DATA_QUERY("第三方调用数据接口", "QUERY"),
    DATASERVICE_APP_CREATE("新建外部应用", "CREATE"),
    DATASERVICE_APP_UPDATE("修改外部应用", "UPDATE"),
    DATASERVICE_APP_DISABLE("停用外部应用", "DISABLE"),
    DATASERVICE_TOKEN_ISSUE("发放外部应用令牌", "CREATE"),
    DATASERVICE_TOKEN_REVOKE("作废外部应用令牌", "REVOKE"),
    PRODUCT_SHARING_GRANT("数据产品授权", "GRANT"),
    DATASERVICE_GRANT_CHANGE("变更外部应用接口授权", "GRANT"),
    DATASERVICE_IP_CHANGE("变更外部应用 IP 白名单", "UPDATE");

    public static final String PRODUCER = "dts-dataservice";
    public static final String SOURCE_SYSTEM = "dataservice";
    public static final String MODULE_KEY = "services.external-apps";
    public static final String MODULE_NAME = "外部应用";
    public static final String TARGET_TABLE = "ds_external_app";
    /** Machine actor for third-party calls; dts-admin accepts it only from dts-dataservice. */
    public static final String OPEN_API_ACTOR = "_system:open-api";

    private final String displayName;
    private final String operationType;

    AuditActions(String displayName, String operationType) {
        this.displayName = displayName;
        this.operationType = operationType;
    }

    public String displayName() {
        return displayName;
    }

    public String operationType() {
        return operationType;
    }
}
