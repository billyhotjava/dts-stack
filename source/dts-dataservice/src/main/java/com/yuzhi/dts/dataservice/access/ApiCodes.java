package com.yuzhi.dts.dataservice.access;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Grantable open APIs and their paths (F3/T02). */
public final class ApiCodes {

    public static final String MDM_DEPTS = "mdm.depts";
    public static final String MDM_USERS = "mdm.users";
    public static final String PING_PATH = "/openapi/mdm/v1/ping";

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

    public static Set<String> all() {
        return LABELS.keySet();
    }

    public static Map<String, String> labels() {
        return Map.copyOf(LABELS);
    }

    /** Returns the api code for an exact path, or null when the path is not a published API. */
    public static String forPath(String path) {
        return path == null ? null : PATH_TO_CODE.get(path);
    }
}
