package com.yuzhi.dts.mdm.domain;

import java.time.Instant;
import java.util.Map;

public record MdmChangeLogEntry(
    long changeSeq,
    String entityType,
    String entityCode,
    String changeType,
    Map<String, Object> payload,
    Instant changedAt
) {
    public static final String ENTITY_DEPT = "DEPT";
    public static final String ENTITY_PERSON = "PERSON";

    public static final String CHANGE_UPSERT = "UPSERT";
    public static final String CHANGE_DISABLE = "DISABLE";
    public static final String CHANGE_DELETE = "DELETE";
}
