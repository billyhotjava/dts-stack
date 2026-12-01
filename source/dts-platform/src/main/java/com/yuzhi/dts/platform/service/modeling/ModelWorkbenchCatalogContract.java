package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.Layer;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Read-only projection contract for the model workbench table. */
public final class ModelWorkbenchCatalogContract {

    public static final String SORT_UPDATED_AT_DESC = "updatedAt,desc";
    public static final String SORT_UPDATED_AT_ASC = "updatedAt,asc";
    public static final String SORT_NAME_ASC = "name,asc";
    public static final String SORT_NAME_DESC = "name,desc";

    private ModelWorkbenchCatalogContract() {}

    public enum EntryKind {
        DIMENSION_DEFINITION,
        MODEL_SPEC,
    }

    public record CatalogEntry(
        EntryKind kind,
        UUID id,
        String name,
        String code,
        UUID planId,
        UUID domainId,
        String objectType,
        String layer,
        String status,
        int revision,
        @JsonInclude(JsonInclude.Include.NON_NULL) Instant updatedAt
    ) {
        public CatalogEntry(
            EntryKind kind,
            UUID id,
            String name,
            String code,
            UUID planId,
            UUID domainId,
            String objectType,
            String layer,
            String status,
            int revision
        ) {
            this(kind, id, name, code, planId, domainId, objectType, layer, status, revision, null);
        }
    }

    public record CatalogQuery(
        int page,
        int size,
        String query,
        UUID planId,
        UUID domainId,
        String objectType,
        Layer layer,
        String status,
        @JsonInclude(JsonInclude.Include.NON_NULL) String sort
    ) {
        public CatalogQuery(
            int page,
            int size,
            String query,
            UUID planId,
            UUID domainId,
            String objectType,
            Layer layer,
            String status
        ) {
            this(page, size, query, planId, domainId, objectType, layer, status, null);
        }
    }

    public record CatalogPage(
        List<CatalogEntry> content,
        long totalElements,
        int page,
        int size,
        int totalPages,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<UUID> matchingModelIds
    ) {
        public CatalogPage {
            content = content == null ? List.of() : List.copyOf(content);
            matchingModelIds = matchingModelIds == null ? null : List.copyOf(matchingModelIds);
        }

        public CatalogPage(List<CatalogEntry> content, long totalElements, int page, int size, int totalPages) {
            this(content, totalElements, page, size, totalPages, null);
        }

        public static CatalogPage empty(int page, int size) {
            return new CatalogPage(List.of(), 0, page, size, 0);
        }
    }
}
