package com.yuzhi.dts.admin.service.openmdm;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import java.util.List;

/** F1 contract: body of {@code GET /api/internal/open-mdm/v1/depts|users}. */
@JsonPropertyOrder({ "version", "generatedAt", "count", "items" })
public record OpenMdmExportResponse<T>(String version, String generatedAt, int count, List<T> items) {}
