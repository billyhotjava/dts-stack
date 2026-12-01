package com.yuzhi.dts.mdm.web;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/**
 * Open-MDM v1 person item — byte-for-byte wire parity with dts-admin OpenMdmUserItem.
 * Deliberately carries no identity-card field (ADR-7).
 */
@JsonPropertyOrder(
    {
        "diepId",
        "userCode",
        "userName",
        "status",
        "sort",
        "securityLevel",
        "orgCode",
        "deptCode",
        "createTime",
        "updateTime",
        "partnerCodes",
    }
)
public record OpenMdmUserItem(
    String diepId,
    String userCode,
    String userName,
    int status,
    String sort,
    String securityLevel,
    String orgCode,
    String deptCode,
    String createTime,
    String updateTime,
    String partnerCodes
) {}
