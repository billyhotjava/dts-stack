package com.yuzhi.dts.dataservice.mdm;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;

/** dts-admin {@code GET /api/internal/open-mdm/v1/*} response (F1 contract). */
@JsonIgnoreProperties(ignoreUnknown = true)
public record MdmExportResponse<T>(String version, String generatedAt, Integer count, List<T> items) {
    public static final String SUPPORTED_VERSION = "v1";
}
