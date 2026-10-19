package com.yuzhi.dts.platform.service.modeling.imports.kit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.List;

final class ModelImportKitSnapshot {
    private ModelImportKitSnapshot() {}
    static ArrayNode sources(ObjectMapper mapper, List<ModelImportOfflineKitService.KitTable> tables) {
        ArrayNode sources = mapper.createArrayNode();
        for (var table : tables) {
            var row = sources.addObject();
            row.put("namespace", table.namespace());
            row.put("name", table.name());
            if (table.assetId() != null) row.put("assetKey", table.assetId().toString());
            if (table.classification() != null) row.put("classification", table.classification());
            row.set("columns", mapper.valueToTree(table.columns()));
        }
        return sources;
    }
}
