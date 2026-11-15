package com.yuzhi.dts.ingestion.service.dto;

import java.time.Instant;

public record IngestionHistorySyncDTO(String status, Instant checkedAt, String message) {}
