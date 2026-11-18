package com.yuzhi.dts.dataservice.access;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Grantable open APIs and their paths. Master data (F3/T02) is served locally; data APIs (Sprint110 F6) are published in
 * dts-platform "数据 API 管理" and granted as {@code data.<code>}.
 */
public final class ApiCodes {

    public static final String MDM_DEPTS = "mdm.depts";
    public static final String MDM_USERS = "mdm.users";
    public static final String PING_PATH = "/openapi/mdm/v1/ping";
    public static final String DATA_PREFIX = "data.";
    public static final String DATA_PATH_PREFIX = "/openapi/data/v1/";
    /** Same characters the platform accepts for an API code. */
    static final Pattern DATA_CODE = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$");

    private static final Map<String, String> PATH_TO_CODE;
    private static final Map<String, String> LABELS;

    static {
        Map<String, String> paths = new LinkedHashMap<>();
        paths.put("/openapi/mdm/v1/depts", MDM_DEPTS);
        paths.put("/openapi/mdm/v1/users", MDM_USERS);
        PATH_TO_CODE = Map.copyOf(paths);
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put(MDM_DEPTS, "组织和部门");
        labels.put(MDM_USERS, "用户");
        LABELS = labels;
    }

    private ApiCodes() {}

    /** Master-data API codes. */
    public static Set<String> mdm() {
        return LABELS.keySet();
    }

    /** Master-data labels, in display order. */
    public static Map<String, String> mdmLabels() {
        return new LinkedHashMap<>(LABELS);
    }

    public static boolean isData(String apiCode) {
        return apiCode != null && apiCode.startsWith(DATA_PREFIX);
    }

    /** A master-data code, or {@code data.<code>} with a well-formed platform code (publication is checked separately). */
    public static boolean isWellFormed(String apiCode) {
        return mdm().contains(apiCode) || (isData(apiCode) && DATA_CODE.matcher(platformCode(apiCode)).matches());
    }

    public static String dataCode(String platformCode) {
        return DATA_PREFIX + platformCode;
    }

    /** The platform code of a {@code data.<code>} grant. */
    public static String platformCode(String apiCode) {
        return apiCode.substring(DATA_PREFIX.length());
    }

    /** What a request path calls, or null when the path is not a published API. */
    public static Route route(String path) {
        if (path == null) {
            return null;
        }
        String mdm = PATH_TO_CODE.get(path);
        if (mdm != null) {
            return new Route(mdm, "GET", false);
        }
        if (!path.startsWith(DATA_PATH_PREFIX)) {
            return null;
        }
        String rest = path.substring(DATA_PATH_PREFIX.length());
        boolean batch = rest.endsWith("/batch");
        String code = batch ? rest.substring(0, rest.length() - "/batch".length()) : rest;
        if (!DATA_CODE.matcher(code).matches()) {
            return null;
        }
        return new Route(dataCode(code), "POST", batch);
    }

    /** {@code apiCode} is what grants and statistics use; {@code method} is the only accepted HTTP method. */
    public record Route(String apiCode, String method, boolean batch) {
        public boolean data() {
            return isData(apiCode);
        }
    }
}
