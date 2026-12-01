package com.yuzhi.dts.mdm.domain;

import java.time.Instant;
import java.util.Map;

public record MdmPersonImportDetail(
    Long id,
    String batchId,
    String personCode,
    String externalId,
    String deptCode,
    String grade,
    String rawSecurityLevel,
    String partnerCodes,
    String sourceType,
    Map<String, Object> payload,
    Map<String, Object> attributes,
    Instant importedAt
) {}
