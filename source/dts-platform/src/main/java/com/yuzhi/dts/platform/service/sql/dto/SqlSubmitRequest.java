package com.yuzhi.dts.platform.service.sql.dto;

public record SqlSubmitRequest(
    String sqlText,
    String datasource,
    String catalog,
    String schema,
    String clientRequestId,
    Integer fetchSize,
    Boolean dryRun,
    String subqueryViewName
) {
    public SqlSubmitRequest(String sqlText, String datasource, String catalog, String schema, String clientRequestId,
        Integer fetchSize, Boolean dryRun) {
        this(sqlText, datasource, catalog, schema, clientRequestId, fetchSize, dryRun, null);
    }
}
