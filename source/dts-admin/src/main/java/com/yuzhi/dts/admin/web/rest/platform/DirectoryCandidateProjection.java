package com.yuzhi.dts.admin.web.rest.platform;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** New selections exclude unavailable MDM data; historical and administrative reads stay complete. */
public final class DirectoryCandidateProjection {
    private DirectoryCandidateProjection() {}

    /** Locally created departments predate MDM status; imported data uses 1 (available) or 0 (unavailable). */
    public static boolean availableDepartmentStatus(String status) {
        return status == null || status.isBlank() || "1".equals(status.trim());
    }

    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> availableOrganizationTree(List<Map<String, Object>> nodes) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> node : nodes) {
            List<Map<String, Object>> children = node.get("children") instanceof List<?> nested
                ? availableOrganizationTree((List<Map<String, Object>>) nested) : List.of();
            boolean available = availableDepartmentStatus((String) node.get("status"));
            if (!available && children.isEmpty()) continue;
            Map<String, Object> candidate = new LinkedHashMap<>(node);
            if (!available) candidate.put("disabled", true);
            if (node.containsKey("children")) candidate.put("children", children);
            result.add(candidate);
        }
        return result;
    }
}
