package com.yuzhi.dts.dataservice.mdm;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * One person as delivered by the dts-admin internal export (F1 contract). It carries no identity
 * card number (ADR-7); {@link MdmUserView} adds the empty {@code identityCard} for third parties.
 * Unknown fields, including any identity-card field, are dropped on parse.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record MdmUser(
    String diepId,
    String userCode,
    String userName,
    Integer status,
    String sort,
    String securityLevel,
    String orgCode,
    String deptCode,
    String createTime,
    String updateTime,
    String partnerCodes
) {}
