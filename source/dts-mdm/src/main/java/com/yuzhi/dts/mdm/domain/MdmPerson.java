package com.yuzhi.dts.mdm.domain;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

public record MdmPerson(
    Long id,
    String personCode,
    String account,
    String fullName,
    String deptCode,
    String orgCode,
    String diepId,
    String title,
    String grade,
    String email,
    String phone,
    String securityLevel,
    String rawMdmSecurityLevel,
    String partnerCodes,
    String sourceType,
    String maintenanceOwner,
    int mdmEnabled,
    int status,
    Instant createdAt,
    Instant updatedAt
) {
    /** Canonical business-state map used for change logs, reconciliation, and row-level rollback checks. */
    public Map<String, Object> toStateMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("personCode", personCode);
        map.put("account", account);
        map.put("fullName", fullName);
        map.put("deptCode", deptCode);
        map.put("orgCode", orgCode);
        map.put("diepId", diepId);
        map.put("title", title);
        map.put("grade", grade);
        map.put("email", email);
        map.put("phone", phone);
        map.put("securityLevel", securityLevel);
        map.put("rawMdmSecurityLevel", rawMdmSecurityLevel);
        map.put("partnerCodes", partnerCodes);
        map.put("sourceType", sourceType);
        map.put("maintenanceOwner", maintenanceOwner);
        map.put("mdmEnabled", mdmEnabled);
        map.put("status", status);
        return map;
    }
}
