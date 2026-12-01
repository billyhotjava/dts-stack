package com.yuzhi.dts.mdm.domain;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

public record MdmOrganization(
    Long id,
    String deptCode,
    String parentDeptCode,
    String mdmParentCode,
    String deptName,
    String shortName,
    String orgCode,
    String diepId,
    String mdmType,
    String sourceType,
    String maintenanceOwner,
    boolean enabled,
    String sortOrder,
    String dataLevel,
    String contact,
    String phone,
    String description,
    Instant createdAt,
    Instant updatedAt
) {
    /** Canonical business-state map used for change logs, reconciliation, and row-level rollback checks. */
    public Map<String, Object> toStateMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("deptCode", deptCode);
        map.put("parentDeptCode", parentDeptCode);
        map.put("mdmParentCode", mdmParentCode);
        map.put("deptName", deptName);
        map.put("shortName", shortName);
        map.put("orgCode", orgCode);
        map.put("diepId", diepId);
        map.put("mdmType", mdmType);
        map.put("sourceType", sourceType);
        map.put("maintenanceOwner", maintenanceOwner);
        map.put("enabled", enabled);
        map.put("sortOrder", sortOrder);
        map.put("dataLevel", dataLevel);
        map.put("contact", contact);
        map.put("phone", phone);
        map.put("description", description);
        return map;
    }
}
