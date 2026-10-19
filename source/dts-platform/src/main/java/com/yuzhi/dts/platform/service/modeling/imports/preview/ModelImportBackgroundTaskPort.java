package com.yuzhi.dts.platform.service.modeling.imports.preview;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;

/** The HTTP boundary supplies the same authenticated command pipeline to restartable import jobs. */
public interface ModelImportBackgroundTaskPort {
    enum TaskKind { PREVIEW, INSPECT }
    record Result(UUID referenceId, JsonNode payload) {}
    Result execute(TaskKind kind, UUID planId, JsonNode input, byte[] archive);
}
