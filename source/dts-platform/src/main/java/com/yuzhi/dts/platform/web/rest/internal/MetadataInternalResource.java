package com.yuzhi.dts.platform.web.rest.internal;

import com.yuzhi.dts.platform.domain.catalog.CatalogColumnSchema;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogTableSchema;
import com.yuzhi.dts.platform.repository.catalog.CatalogColumnSchemaRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogTableSchemaRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.policy.DataLevel;
import com.yuzhi.dts.platform.service.services.DataApiQueryException;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal metadata query endpoints called exclusively by dts-dataservice (v2.2.5 S8/T02).
 */
@RestController
@RequestMapping("/api/internal/metadata/v1")
@PreAuthorize(
    "hasAuthority('" + AuthoritiesConstants.SERVICE_INTERNAL + "') and authentication.name == 'service:dts-dataservice'"
)
@Transactional(readOnly = true)
public class MetadataInternalResource {

    static final String APP_CODE_HEADER = "X-DTS-App-Code";
    static final String APP_MAX_LEVEL_HEADER = "X-DTS-App-Max-Level";
    static final int MAX_PAGE_SIZE = 200;

    private final CatalogDatasetRepository datasetRepo;
    private final CatalogTableSchemaRepository tableSchemaRepo;
    private final CatalogColumnSchemaRepository columnSchemaRepo;

    public MetadataInternalResource(
        CatalogDatasetRepository datasetRepo,
        CatalogTableSchemaRepository tableSchemaRepo,
        CatalogColumnSchemaRepository columnSchemaRepo
    ) {
        this.datasetRepo = datasetRepo;
        this.tableSchemaRepo = tableSchemaRepo;
        this.columnSchemaRepo = columnSchemaRepo;
    }

    @GetMapping("/assets")
    public Map<String, Object> assets(
        @RequestHeader(APP_CODE_HEADER) String appCode,
        @RequestHeader(value = APP_MAX_LEVEL_HEADER, required = false) String appMaxLevel,
        @RequestParam(required = false) String keyword,
        @RequestParam(required = false) String domain,
        @RequestParam(required = false) String dept,
        @RequestParam(required = false) String maxLevel,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size
    ) {
        DataLevel cap = resolveEffectiveCap(appMaxLevel, maxLevel);
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(size, MAX_PAGE_SIZE));
        String kw = StringUtils.hasText(keyword) ? keyword.trim().toLowerCase(Locale.ROOT) : null;
        String dom = StringUtils.hasText(domain) ? domain.trim().toLowerCase(Locale.ROOT) : null;
        String dep = StringUtils.hasText(dept) ? dept.trim().toLowerCase(Locale.ROOT) : null;

        List<CatalogDataset> filtered = datasetRepo
            .findAll()
            .stream()
            .filter(d -> d != null && Boolean.TRUE.equals(d.getEnabled()))
            .filter(d -> withinLevel(d.getClassification(), cap))
            .filter(d -> {
                if (kw == null) return true;
                String name = d.getName() != null ? d.getName().toLowerCase(Locale.ROOT) : "";
                String table = d.getHiveTable() != null ? d.getHiveTable().toLowerCase(Locale.ROOT) : "";
                String desc = d.getDescription() != null ? d.getDescription().toLowerCase(Locale.ROOT) : "";
                return name.contains(kw) || table.contains(kw) || desc.contains(kw);
            })
            .filter(d -> {
                if (dom == null) return true;
                String dName = d.getDomain() != null && d.getDomain().getName() != null ? d.getDomain().getName().toLowerCase(Locale.ROOT) : "";
                String dId = d.getDomain() != null && d.getDomain().getId() != null ? d.getDomain().getId().toString().toLowerCase(Locale.ROOT) : "";
                return dName.contains(dom) || dId.equals(dom);
            })
            .filter(d -> {
                if (dep == null) return true;
                String od = d.getOwnerDept() != null ? d.getOwnerDept().toLowerCase(Locale.ROOT) : "";
                return od.equals(dep) || od.contains(dep);
            })
            .sorted(Comparator.comparing(CatalogDataset::getName, Comparator.nullsLast(String::compareToIgnoreCase)))
            .toList();

        int from = Math.min(safePage * safeSize, filtered.size());
        int to = Math.min(from + safeSize, filtered.size());
        List<Map<String, Object>> items = filtered.subList(from, to).stream().map(this::toAssetItem).toList();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("total", filtered.size());
        result.put("page", safePage);
        result.put("size", safeSize);
        return result;
    }

    @GetMapping("/assets/{id}/columns")
    public Map<String, Object> columns(
        @PathVariable("id") UUID id,
        @RequestHeader(APP_CODE_HEADER) String appCode,
        @RequestHeader(value = APP_MAX_LEVEL_HEADER, required = false) String appMaxLevel,
        @RequestParam(required = false) String maxLevel
    ) {
        DataLevel cap = resolveEffectiveCap(appMaxLevel, maxLevel);
        CatalogDataset dataset = datasetRepo
            .findById(id)
            .filter(d -> Boolean.TRUE.equals(d.getEnabled()))
            .orElseThrow(DataApiQueryException::notFound);
        if (!withinLevel(dataset.getClassification(), cap)) {
            throw DataApiQueryException.levelNotAllowed();
        }
        List<CatalogTableSchema> tables = tableSchemaRepo.findByDataset(dataset);
        List<Map<String, Object>> items = tables.isEmpty()
            ? List.of()
            : columnSchemaRepo
                .findByTableIn(tables)
                .stream()
                .filter(c -> c != null && StringUtils.hasText(c.getName()))
                .map(c -> toColumnItem(c, dataset))
                .toList();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("assetId", id.toString());
        result.put("assetName", dataset.getName());
        result.put("items", items);
        return result;
    }

    @ExceptionHandler(DataApiQueryException.class)
    ResponseEntity<Map<String, String>> rejected(DataApiQueryException ex) {
        return ResponseEntity.status(ex.status()).body(Map.of("code", ex.code(), "message", ex.getMessage()));
    }

    private Map<String, Object> toAssetItem(CatalogDataset d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.getId() != null ? d.getId().toString() : null);
        m.put("name", d.getName());
        m.put("type", d.getType());
        m.put("database", d.getHiveDatabase());
        m.put("table", d.getHiveTable());
        m.put("domain", d.getDomain() != null ? d.getDomain().getName() : null);
        m.put("dept", d.getOwnerDept());
        m.put("owner", d.getOwner());
        m.put("classification", d.getClassification());
        m.put("description", d.getDescription());
        m.put("warehouseLayer", d.getWarehouseLayer());
        return m;
    }

    private Map<String, Object> toColumnItem(CatalogColumnSchema c, CatalogDataset dataset) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", c.getName());
        m.put("dataType", c.getDataType());
        m.put("nullable", c.getNullable());
        m.put("comment", c.getComment());
        String classification = null;
        if (c.getTable() != null && StringUtils.hasText(c.getTable().getClassification())) {
            classification = c.getTable().getClassification().trim();
        } else if (dataset != null && StringUtils.hasText(dataset.getClassification())) {
            classification = dataset.getClassification().trim();
        }
        m.put("classification", classification);
        m.put("sensitiveTags", c.getSensitiveTags());
        return m;
    }

    private DataLevel resolveEffectiveCap(String appMaxLevel, String queryMaxLevel) {
        DataLevel appLevel = StringUtils.hasText(appMaxLevel) ? DataLevel.normalize(appMaxLevel) : null;
        DataLevel reqLevel = StringUtils.hasText(queryMaxLevel) ? DataLevel.normalize(queryMaxLevel) : null;
        if (StringUtils.hasText(appMaxLevel) && appLevel == null) {
            throw DataApiQueryException.badRequest("应用最高密级不合法：" + appMaxLevel);
        }
        if (StringUtils.hasText(queryMaxLevel) && reqLevel == null) {
            throw DataApiQueryException.badRequest("查询密级参数不合法：" + queryMaxLevel);
        }
        if (appLevel != null && reqLevel != null) {
            if (reqLevel.rank() > appLevel.rank()) {
                throw DataApiQueryException.levelNotAllowed();
            }
            return reqLevel;
        }
        return appLevel != null ? appLevel : reqLevel;
    }

    private boolean withinLevel(String assetClassification, DataLevel cap) {
        if (cap == null) {
            return true;
        }
        DataLevel assetLevel = DataLevel.normalize(assetClassification);
        if (assetLevel == null) {
            return true;
        }
        return assetLevel.rank() <= cap.rank();
    }
}
