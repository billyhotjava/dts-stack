package com.yuzhi.dts.platform.service.modeling.imports.preview;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetDirectoryReadAdapter;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetDirectoryReadAdapter.OwnerAsset;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetDirectoryVisibilityPolicy;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetKey;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetType;
import com.yuzhi.dts.platform.service.catalog.dto.AssetRef;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Read-only import impact over the existing catalog relationships and metadata visibility policy. */
@Service
public class ModelImportDownstreamAssets {
    private static final int MAX_ASSETS = 5_000;
    private static final int MAX_EDGES = 50_000;
    private final CatalogAssetDirectoryReadAdapter directory;
    private final CatalogAssetDirectoryVisibilityPolicy visibility;
    private final ObjectMapper mapper;

    public ModelImportDownstreamAssets(CatalogAssetDirectoryReadAdapter directory,
        CatalogAssetDirectoryVisibilityPolicy visibility, ObjectMapper mapper) {
        this.directory = directory;
        this.visibility = visibility;
        this.mapper = mapper;
    }

    /** A lazy snapshot belongs to one preview/actor, never to a shared cache or another run. */
    public Lookup lookup(String activeDepartment) { return new Lookup(activeDepartment); }

    public final class Lookup {
        private final String department;
        private final Map<AssetRef, OwnerAsset> assets = new HashMap<>();
        private final Map<AssetRef, List<AssetRef>> consumers = new HashMap<>();
        private boolean loaded;
        private boolean unavailable;
        private boolean complete = true;

        private Lookup(String department) { this.department = department; }

        public ObjectNode inspect(UUID modelSpecId) {
            ObjectNode result = mapper.createObjectNode();
            try {
                load();
                result.put("assetCheck", complete ? "COMPLETE" : "INCOMPLETE");
                if (!complete) return result;
                var pending = new ArrayDeque<AssetRef>();
                var seen = new HashSet<AssetRef>();
                pending.add(new AssetRef("SEMANTIC_MODEL", CatalogAssetKey.semanticModel(modelSpecId.toString())));
                List<OwnerAsset> visible = new ArrayList<>();
                int hidden = 0;
                while (!pending.isEmpty()) {
                    AssetRef source = pending.removeFirst();
                    if (!seen.add(source)) continue;
                    if (seen.size() > MAX_ASSETS) {
                        result.put("assetCheck", "INCOMPLETE");
                        break;
                    }
                    OwnerAsset asset = assets.get(source);
                    if (asset != null && published(asset)) {
                        if (visibility.canRead(asset, department)) visible.add(asset);
                        else hidden++;
                    }
                    pending.addAll(consumers.getOrDefault(source, List.of()));
                }
                visible.sort(Comparator.comparing(OwnerAsset::displayName, Comparator.nullsLast(String::compareTo))
                    .thenComparing(OwnerAsset::assetKey));
                var rows = result.putArray("assets");
                visible.stream().limit(50).forEach(asset -> {
                    ObjectNode row = rows.addObject();
                    row.put("assetType", asset.assetType().name());
                    row.put("assetKey", asset.assetKey());
                    row.put("name", asset.displayName());
                    row.put("status", asset.lifecycleStatus());
                    row.put("route", asset.detailRoute());
                });
                result.put("assetTotal", visible.size() + hidden);
                result.put("hiddenAssets", hidden);
                result.put("assetsTruncated", visible.size() > 50);
            } catch (RuntimeException failure) {
                unavailable = true;
                // This is advisory evidence; failure must remain visible and must not look like zero impact.
                result.removeAll();
                result.put("assetCheck", "UNAVAILABLE");
            }
            return result;
        }

        private void load() {
            if (unavailable) throw new IllegalStateException("Catalog dependency snapshot unavailable");
            if (loaded) return;
            loaded = true;
            List<OwnerAsset> rows = directory.load(Set.of(CatalogAssetType.BI_DATASET, CatalogAssetType.SCREEN));
            if (rows.size() > MAX_ASSETS) { complete = false; return; }
            rows.forEach(asset -> assets.put(new AssetRef(asset.assetType().name(), asset.assetKey()), asset));
            var relationships = directory.loadRelationships(new ArrayList<>(assets.keySet()));
            int edges = 0;
            for (var entry : relationships.entrySet()) {
                for (var relationship : entry.getValue()) {
                    if (!"OUTGOING".equals(relationship.direction()) ||
                        !Set.of("DERIVED_FROM", "VISUALIZES").contains(relationship.relationType())) continue;
                    if (++edges > MAX_EDGES) { complete = false; return; }
                    AssetRef upstream = new AssetRef(relationship.assetType(), relationship.assetKey());
                    consumers.computeIfAbsent(upstream, ignored -> new ArrayList<>()).add(entry.getKey());
                }
            }
        }

        private boolean published(OwnerAsset asset) {
            return asset.assetType() == CatalogAssetType.BI_DATASET
                ? "PUBLISHED".equalsIgnoreCase(asset.lifecycleStatus())
                : asset.assetType() == CatalogAssetType.SCREEN && "ONLINE".equalsIgnoreCase(asset.lifecycleStatus());
        }
    }
}
