package com.yuzhi.dts.platform.repository.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetSemanticConflictException;
import com.yuzhi.dts.platform.service.catalog.CatalogOwnerDirectory;
import com.yuzhi.dts.platform.service.catalog.CatalogPhysicalLocator;
import com.yuzhi.dts.platform.service.catalog.ManagedCopyTagSupport;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** Catalog-owned persistence of a physical dataset. The caller supplies the transaction and verified identity. */
public class CatalogPhysicalDatasetRepository {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final JdbcTemplate jdbcTemplate;
    private final CatalogOwnerDirectory ownerDirectory;

    public CatalogPhysicalDatasetRepository(JdbcTemplate jdbcTemplate, CatalogOwnerDirectory ownerDirectory) {
        this.jdbcTemplate = jdbcTemplate;
        this.ownerDirectory = ownerDirectory;
    }

    public record Dataset(UUID sourceId, String schemaName, String identifier, String name, UUID domainId,
        String description, String layer, String createdBy, Instant observedAt) {}

    /** Reads the already-registered physical Catalog identity without creating or reconciling anything. */
    public Optional<UUID> findRegisteredQualityDataset(UUID sourceId, String schemaName, String identifier) {
        if (sourceId == null || schemaName == null || identifier == null) {
            return Optional.empty();
        }
        List<UUID> matches = jdbcTemplate.queryForList(
            """
            select id
              from catalog_dataset
             where source_id = ?
               and lower(btrim(hive_database)) = lower(btrim(?))
               and lower(btrim(hive_table)) = lower(btrim(?))
             order by id
            """,
            UUID.class,
            sourceId,
            schemaName,
            identifier
        );
        if (matches.size() > 1) {
            throw new IllegalStateException("Catalog physical locator is ambiguous");
        }
        return matches.stream().findFirst();
    }

    @Transactional
    public UUID register(Dataset dataset, String tags, String actor, Instant now, String requestedClassification,
        String requestedLifecycle) {
        String canonicalClassification = SecurityLevelCatalog.requireDataLevel(
            requestedClassification
        ).code();
        String lifecycle = requiredCatalogLifecycle(requestedLifecycle);
        List<UUID> matching = lockCatalogAssetIds(
            dataset.sourceId(),
            dataset.schemaName(),
            dataset.identifier()
        );
        if (matching.size() > 1) {
            throw new CatalogAssetSemanticConflictException("CATALOG_PHYSICAL_REGISTRATION_CONFLICT",
                "Catalog physical locator is ambiguous; merge the listed legacy asset before retry"
            );
        }
        CatalogOwnerDirectory.Assignment ownership =
            new CatalogOwnerDirectory.Assignment(null, null);
        // An existing empty assignment may have been deliberately cleared by a maintainer.
        // Only the first registration supplies a creator default; reconciliation never transfers ownership.
        if (ownerDirectory != null && matching.isEmpty()) {
            ownership = ownerDirectory.creator(dataset.createdBy()).orElse(ownership);
        }
        UUID proposedId = new CatalogPhysicalLocator(
            dataset.sourceId(),
            dataset.schemaName(),
            dataset.identifier()
        ).assetId();
        if (matching.isEmpty()) {
            jdbcTemplate.update(
                """
                insert into catalog_dataset (
                    id, name, domain_id, type, source_id,
                    classification, owner, owner_dept, hive_database, hive_table,
                    tags, description, warehouse_layer, enabled,
                    exposed_by, lifecycle_status, snapshot_time,
                    created_by, created_date,
                    last_modified_by, last_modified_date
                ) values (
                    ?, ?, ?, 'jdbc', ?, ?, ?, ?, ?, ?, ?, ?, ?, true,
                    'VIEW', ?, ?, ?, ?, ?, ?
                )
                on conflict do nothing
                """,
                proposedId,
                dataset.name(),
                dataset.domainId(),
                dataset.sourceId(),
                canonicalClassification,
                ownership.owner(),
                ownership.department(),
                dataset.schemaName(),
                dataset.identifier(),
                tags,
                dataset.description(),
                dataset.layer(),
                lifecycle,
                Timestamp.from(dataset.observedAt()),
                actor,
                Timestamp.from(now),
                actor,
                Timestamp.from(now)
            );
            matching = lockCatalogAssetIds(
                dataset.sourceId(),
                dataset.schemaName(),
                dataset.identifier()
            );
        }
        if (matching.size() != 1) {
            throw new CatalogAssetSemanticConflictException("CATALOG_PHYSICAL_REGISTRATION_CONFLICT",
                "Catalog physical locator could not be claimed uniquely"
            );
        }
        UUID assetId = matching.getFirst();
        Map<String, Object> current = jdbcTemplate.queryForMap(
            "select source_id, classification, lifecycle_status, tags from catalog_dataset where id = ? for update",
            assetId
        );
        if (current.get("source_id") == null && !assetId.equals(proposedId)) {
            throw new CatalogAssetSemanticConflictException("CATALOG_PHYSICAL_REGISTRATION_CONFLICT",
                "同名历史资产缺少数据源，请先在资产目录核实其归属。");
        }
        String currentClassification = current.get("classification") == null
            ? null
            : current.get("classification").toString();
        String normalizedCurrent = SecurityLevelCatalog.normalizeDataCode(
            currentClassification
        );
        String effectiveClassification = normalizedCurrent == null
            ? canonicalClassification
            : SecurityLevelCatalog.maxDataCode(
                normalizedCurrent,
                canonicalClassification
            );
        String effectiveLifecycle = advanceCatalogLifecycle(
            current.get("lifecycle_status") == null
                ? null
                : current.get("lifecycle_status").toString(),
            lifecycle
        );
        String existingTags = current.get("tags") == null ? null : current.get("tags").toString();
        String mergedTags = ManagedCopyTagSupport.mergeJsonTags(existingTags, tags, OBJECT_MAPPER);
        int assetWrites = jdbcTemplate.update(
            """
            update catalog_dataset
               set name = ?,
                   domain_id = ?,
                   type = 'jdbc',
                   source_id = ?,
                   classification = ?,
                   hive_database = ?,
                   hive_table = ?,
                   tags = cast(? as jsonb)::text,
                   version = version + 1,
                   warehouse_layer = ?,
                   enabled = true,
                   exposed_by = 'VIEW',
                   lifecycle_status = ?,
                   snapshot_time = ?,
                   last_modified_by = ?,
                   last_modified_date = ?
             where id = ?
            """,
            dataset.name(),
            dataset.domainId(),
            dataset.sourceId(),
            effectiveClassification,
            dataset.schemaName(),
            dataset.identifier(),
            mergedTags,
            dataset.layer(),
            effectiveLifecycle,
            Timestamp.from(dataset.observedAt()),
            actor,
            Timestamp.from(now),
            assetId
        );
        if (assetWrites != 1) {
            throw new CatalogAssetSemanticConflictException("CATALOG_PHYSICAL_REGISTRATION_CONFLICT",
                "Catalog dataset was not registered"
            );
        }
        return assetId;
    }

    private static String requiredCatalogLifecycle(String value) {
        if ("ACTIVE".equals(value) || "PENDING_GOVERNANCE".equals(value)) {
            return value;
        }
        throw new IllegalArgumentException("Catalog lifecycle is invalid");
    }

    private static String advanceCatalogLifecycle(
        String current,
        String requested
    ) {
        if ("ACTIVE".equals(requested)) {
            return "ACTIVE";
        }
        if (
            "ACTIVE".equalsIgnoreCase(current) ||
            "PUBLISHED".equalsIgnoreCase(current)
        ) {
            return current.toUpperCase(Locale.ROOT);
        }
        return "PENDING_GOVERNANCE";
    }

    private List<UUID> lockCatalogAssetIds(
        UUID sourceId,
        String schemaName,
        String identifier
    ) {
        return jdbcTemplate.queryForList(
            """
            select id
              from catalog_dataset
             where lower(btrim(hive_database)) = lower(btrim(?))
               and lower(btrim(hive_table)) = lower(btrim(?))
               and (source_id = ? or source_id is null)
             order by source_id nulls last, id
             for update
            """,
            UUID.class,
            schemaName,
            identifier,
            sourceId
        );
    }

}
