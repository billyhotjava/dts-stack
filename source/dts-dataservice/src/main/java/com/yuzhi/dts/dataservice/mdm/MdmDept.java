package com.yuzhi.dts.dataservice.mdm;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/**
 * One department as defined by the integration guide §4.2. The same shape is produced by the
 * dts-admin internal export (F1 contract) and returned to third parties; field order follows the guide.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonPropertyOrder(
    { "diepId", "type", "deptName", "shortName", "deptCode", "parentCode", "status", "sort", "orgCode", "createTime", "changeTime" }
)
public record MdmDept(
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
