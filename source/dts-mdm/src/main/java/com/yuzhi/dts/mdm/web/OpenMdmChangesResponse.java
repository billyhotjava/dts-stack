package com.yuzhi.dts.mdm.web;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import java.util.List;
import java.util.Map;

/** Monotonic State-Pull incremental change feed for {@code GET /api/internal/open-mdm/v1/changes}. */
@JsonPropertyOrder({ "version", "generatedAt", "afterSeq", "nextSeq", "latestSeq", "hasMore", "count", "items" })
public record OpenMdmChangesResponse(
    String version,
    String generatedAt,
    long afterSeq,
    long nextSeq,
    long latestSeq,
    boolean hasMore,
    int count,
    List<OpenMdmChangeItem> items
) {
    @JsonPropertyOrder({ "changeSeq", "entityType", "entityCode", "changeType", "payload", "changedAt" })
    public record OpenMdmChangeItem(
        long changeSeq,
        String entityType,
        String entityCode,
        String changeType,
        Map<String, Object> payload,
        String changedAt
    ) {}
}
