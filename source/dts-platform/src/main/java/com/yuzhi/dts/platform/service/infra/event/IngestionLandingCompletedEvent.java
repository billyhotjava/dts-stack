package com.yuzhi.dts.platform.service.infra.event;

import java.util.UUID;

/** A successful ingestion has landed tables on the managed target data source. */
public record IngestionLandingCompletedEvent(UUID sourceId) {}
