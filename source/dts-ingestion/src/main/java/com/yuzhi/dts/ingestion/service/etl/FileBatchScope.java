package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.ingestion.domain.IngestionTask;

/** Explicit file coverage; codes are supplied by the user, never derived from file contents. */
record FileBatchScope(String scopeCode, String periodCode, String expectedBatchId, Long expectedObjectId) {
    static FileBatchScope of(IngestionTask task) {
        JsonNode source = task.getSourceConfig();
        if (source == null || !source.path("_fileLanding").isObject()) return null;
        JsonNode landing = source.path("_fileLanding");
        FileLoadMode mode = FileLoadMode.of(source);
        String scope = landing.path("scopeCode").asText("").trim();
        String period = landing.path("periodCode").asText("").trim();
        if (mode != FileLoadMode.REPLACE_SCOPE && scope.isEmpty() && period.isEmpty()) return null;
        if (mode == FileLoadMode.REPLACE)
            throw new IllegalArgumentException("FILE_SCOPE_MODE_REQUIRED：请选按业务范围替换，或清除范围与期次后替换本任务");
        validateCode(scope); validateCode(period);
        if (!"full_refresh".equalsIgnoreCase(task.getSyncMode()))
            throw new IllegalArgumentException("FILE_SCOPE_FULL_BATCH_REQUIRED：文件范围覆盖需要完整文件");
        if ("recreate_existing".equals(landing.path("landingMode").asText()))
            throw new IllegalArgumentException("FILE_SCOPE_RECREATE_CONFLICT：按范围写入不能重建整张表");
        if (!landing.has("expectedBatchId") || !landing.path("scopeConfirmed").asBoolean(false))
            throw new IllegalArgumentException("FILE_SCOPE_CONFIRMATION_REQUIRED：请先预览并确认写入范围");
        String expected = landing.path("expectedBatchId").isNull() ? null : landing.path("expectedBatchId").asText();
        if (expected != null && (expected.isBlank() || expected.length() > 128))
            throw new IllegalArgumentException("FILE_SCOPE_BATCH_INVALID");
        JsonNode objectId = landing.path("expectedObjectId");
        if (!objectId.isMissingNode() && !objectId.isNull() && (!objectId.isIntegralNumber() || objectId.asLong() <= 0))
            throw new IllegalArgumentException("FILE_SCOPE_TARGET_INVALID");
        if (source.path("_fileHash").asText("").isBlank())
            throw new IllegalArgumentException("FILE_SCOPE_FILE_HASH_REQUIRED");
        return new FileBatchScope(scope, period, expected, objectId.isIntegralNumber() ? objectId.asLong() : null);
    }

    static void validateCode(String code) {
        if (code == null || !code.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}"))
            throw new IllegalArgumentException("FILE_SCOPE_CODE_INVALID：范围和期次编码须为1～128位字母、数字或._:-");
    }
}
