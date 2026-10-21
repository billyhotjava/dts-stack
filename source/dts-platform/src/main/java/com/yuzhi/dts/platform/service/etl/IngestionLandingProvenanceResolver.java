package com.yuzhi.dts.platform.service.etl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.infra.InfraOdsTableMapping;
import com.yuzhi.dts.platform.repository.infra.InfraOdsTableMappingRepository;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Looks up what the ingestion tasks that land into a physical table declared about it (S10DC-169).
 *
 * <p>Product rule: a table written by a file/database ingestion task inherits the sealed classification
 * (highest level across all tasks landing into it, never a downgrade), the sealed field classifications and
 * the task creator / creator department as initial business owner. Only mappings that explicitly name the
 * catalog source as their landing target are considered, so an equally named table in another data source
 * never inherits a foreign declaration.</p>
 */
@Component
public class IngestionLandingProvenanceResolver {

    private static final Logger LOG = LoggerFactory.getLogger(IngestionLandingProvenanceResolver.class);
    static final String SYSTEM_OWNER = "system";

    private final InfraOdsTableMappingRepository mappingRepository;
    private final ObjectMapper objectMapper;

    public IngestionLandingProvenanceResolver(InfraOdsTableMappingRepository mappingRepository, ObjectMapper objectMapper) {
        this.mappingRepository = mappingRepository;
        this.objectMapper = objectMapper;
    }

    public record IngestionLandingProvenance(
        String classification,
        Map<String, String> fieldClassifications,
        String owner,
        String ownerDept
    ) {
        public boolean hasOwner() {
            return StringUtils.hasText(owner);
        }

        /**
         * Give the landed asset its creator ownership when nobody has assigned one yet.
         *
         * <p>Catalog sync falls back to the technical connection account (for example {@code biadmin})
         * or {@code system}; those are placeholders, not business owners. A maintainer assignment, i.e.
         * any other owner or a department differing from the recorded declaration, is never overwritten.
         * A department already inherited from this declaration does not make a technical-account placeholder a business owner.</p>
         *
         * @return true when the dataset was changed
         */
        public boolean applyOwnershipTo(CatalogDataset dataset, String technicalAccount) {
            if (dataset == null || !hasOwner()) {
                return false;
            }
            boolean differentDepartment = StringUtils.hasText(dataset.getOwnerDept())
                && (!StringUtils.hasText(ownerDept) || !dataset.getOwnerDept().trim().equals(ownerDept.trim()));
            if (differentDepartment || !isPlaceholderOwner(dataset.getOwner(), technicalAccount)) {
                return false;
            }
            boolean changed = !owner.equals(dataset.getOwner());
            dataset.setOwner(owner);
            if (!StringUtils.hasText(dataset.getOwnerDept()) && StringUtils.hasText(ownerDept)) {
                dataset.setOwnerDept(ownerDept);
                changed = true;
            }
            return changed;
        }

        private static boolean isPlaceholderOwner(String currentOwner, String technicalAccount) {
            if (!StringUtils.hasText(currentOwner)) {
                return true;
            }
            String normalized = currentOwner.trim();
            return SYSTEM_OWNER.equalsIgnoreCase(normalized) ||
                (StringUtils.hasText(technicalAccount) && technicalAccount.trim().equalsIgnoreCase(normalized));
        }

        /** Highest declared level for a landed column, never lower than the table level. */
        public String columnClassification(String column) {
            String declared = null;
            if (StringUtils.hasText(column) && fieldClassifications != null) {
                declared = fieldClassifications.get(column.trim().toLowerCase(Locale.ROOT));
            }
            return SecurityLevelCatalog.maxDataCode(classification, declared);
        }
    }

    public Optional<IngestionLandingProvenance> resolve(UUID targetSourceId, String schema, String table) {
        if (targetSourceId == null || !StringUtils.hasText(table)) {
            return Optional.empty();
        }
        List<InfraOdsTableMapping> candidates;
        try {
            candidates = mappingRepository.findByEnabledTrueAndOdsTableIgnoreCaseOrderByCreatedDateDesc(table.trim());
        } catch (RuntimeException ex) {
            LOG.warn("Ingestion landing provenance lookup failed for {}.{}: {}", schema, table, ex.getMessage());
            return Optional.empty();
        }
        if (candidates == null || candidates.isEmpty()) {
            return Optional.empty();
        }
        String classification = null;
        Map<String, String> fields = new LinkedHashMap<>();
        String owner = null;
        String ownerDept = null;
        boolean matched = false;
        for (InfraOdsTableMapping mapping : candidates) {
            if (mapping == null || !targetSourceId.equals(mapping.getTargetDataSourceId()) || !sameSchema(schema, mapping.getOdsSchema())) {
                continue;
            }
            matched = true;
            classification = maxLevel(classification, mapping.getLandingClassification());
            readFieldClassifications(mapping.getLandingFieldClassifications()).forEach((column, level) ->
                fields.merge(column, level, IngestionLandingProvenanceResolver::maxLevel)
            );
            // Candidates are newest first: the earliest registration supplies the creator default.
            if (StringUtils.hasText(mapping.getOwner())) {
                owner = mapping.getOwner().trim();
                ownerDept = StringUtils.hasText(mapping.getOwnerDept()) ? mapping.getOwnerDept().trim() : null;
            }
        }
        if (!matched || (!StringUtils.hasText(classification) && fields.isEmpty() && !StringUtils.hasText(owner))) {
            return Optional.empty();
        }
        return Optional.of(new IngestionLandingProvenance(classification, Map.copyOf(fields), owner, ownerDept));
    }

    private Map<String, String> readFieldClassifications(String json) {
        if (!StringUtils.hasText(json)) {
            return Map.of();
        }
        try {
            Map<String, Object> raw = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {});
            Map<String, String> normalized = new LinkedHashMap<>();
            raw.forEach((column, level) -> {
                String code = normalizeLevel(level == null ? null : level.toString());
                if (StringUtils.hasText(column) && code != null) {
                    normalized.merge(column.trim().toLowerCase(Locale.ROOT), code, IngestionLandingProvenanceResolver::maxLevel);
                }
            });
            return normalized;
        } catch (Exception ex) {
            LOG.debug("Ignoring unreadable landing field classifications: {}", ex.getMessage());
            return Map.of();
        }
    }

    private static boolean sameSchema(String expected, String actual) {
        String left = StringUtils.hasText(expected) ? expected.trim() : "";
        String right = StringUtils.hasText(actual) ? actual.trim() : "";
        return left.equalsIgnoreCase(right);
    }

    static String maxLevel(String current, String candidate) {
        String normalized = normalizeLevel(candidate);
        if (normalized == null) {
            return normalizeLevel(current);
        }
        String normalizedCurrent = normalizeLevel(current);
        return normalizedCurrent == null ? normalized : SecurityLevelCatalog.maxDataCode(normalizedCurrent, normalized);
    }

    static String normalizeLevel(String level) {
        if (!StringUtils.hasText(level)) {
            return null;
        }
        try {
            return SecurityLevelCatalog.requireDataLevel(level).code();
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
