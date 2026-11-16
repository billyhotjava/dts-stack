package com.yuzhi.dts.dataservice.mdm;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/** User record returned to third parties; field order follows the integration guide §5.2. */
@JsonPropertyOrder(
    {
        "diepId",
        "userCode",
        "userName",
        "status",
        "sort",
        "identityCard",
        "securityLevel",
        "orgCode",
        "deptCode",
        "createTime",
        "updateTime",
        "partnerCodes",
    }
)
public record MdmUserView(
    String diepId,
    String userCode,
    String userName,
    Integer status,
    String sort,
    String identityCard,
    String securityLevel,
    String orgCode,
    String deptCode,
    String createTime,
    String updateTime,
    String partnerCodes
) {
    /** ADR-7: identity card numbers are never provided; the field stays for format compatibility. */
    public static final String IDENTITY_CARD_NOT_PROVIDED = "";

    public static MdmUserView of(MdmUser user) {
        return new MdmUserView(
            user.diepId(),
            user.userCode(),
            user.userName(),
            user.status(),
            user.sort(),
            IDENTITY_CARD_NOT_PROVIDED,
            user.securityLevel(),
            user.orgCode(),
            user.deptCode(),
            user.createTime(),
            user.updateTime(),
            user.partnerCodes()
        );
    }
}
