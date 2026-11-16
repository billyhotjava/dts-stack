package com.yuzhi.dts.admin.service.openmdm;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/** F1 contract: one department, field order as in the integration guide §4.2. All values are non-null strings. */
@JsonPropertyOrder(
    { "diepId", "type", "deptName", "shortName", "deptCode", "parentCode", "status", "sort", "orgCode", "createTime", "changeTime" }
)
public record OpenMdmDeptItem(
    String diepId,
    String type,
    String deptName,
    String shortName,
    String deptCode,
    String parentCode,
    String status,
    String sort,
    String orgCode,
    String createTime,
    String changeTime
) {}
