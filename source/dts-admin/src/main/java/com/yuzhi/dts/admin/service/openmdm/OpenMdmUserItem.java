package com.yuzhi.dts.admin.service.openmdm;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/**
 * F1 contract: one person. There is deliberately no identity-card field: {@code national_id} never leaves
 * dts-admin (ADR-7); dts-dataservice adds the empty {@code identityCard} for third parties.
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
