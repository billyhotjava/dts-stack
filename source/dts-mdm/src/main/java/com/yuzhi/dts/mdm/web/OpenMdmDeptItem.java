package com.yuzhi.dts.mdm.web;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/**
 * Open-MDM v1 department item — byte-for-byte wire parity with dts-admin OpenMdmDeptItem
 * (integration guide §4.2). All values are non-null strings.
 */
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
