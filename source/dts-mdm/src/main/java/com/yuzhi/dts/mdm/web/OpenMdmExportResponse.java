package com.yuzhi.dts.mdm.web;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import java.util.List;

/** Open-MDM v1 response envelope for {@code GET /api/internal/open-mdm/v1/depts|users}. */
@JsonPropertyOrder({ "version", "generatedAt", "count", "items" })
public record OpenMdmExportResponse<T>(String version, String generatedAt, int count, List<T> items) {}
