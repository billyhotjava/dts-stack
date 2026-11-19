package com.yuzhi.dts.platform.service.catalog;

import com.yuzhi.dts.common.security.SharingApproval;
import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataProduct;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataProductMember;
import com.yuzhi.dts.platform.domain.governance.GovIndicatorDefinition;
import com.yuzhi.dts.platform.domain.service.SvcApi;
import com.yuzhi.dts.platform.repository.catalog.CatalogDataProductMemberRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDataProductRepository;
import com.yuzhi.dts.platform.repository.governance.GovIndicatorDefinitionRepository;
import com.yuzhi.dts.platform.repository.service.SvcApiRepository;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetPortalService.AssetSummary;
import com.yuzhi.dts.platform.service.services.ApiCatalogService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

/**
 * Data products (数据产品, Sprint110 F7). A product groups catalog assets and core indicators; its members are stored
 * with the shared asset identity. Publishing is decided here: a product needs at least one member asset. Data level,
 * owner department, indicators and refresh SLA are optional and never block publishing.
 */
@Service
@Transactional
public class CatalogDataProductService {

    static final int MAX_MEMBERS = 500;
    private static final int MAX_PAGE_SIZE = 100;
    private static final Pattern CODE_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_.-]{1,63}$");
    private static final String INDICATOR_TYPE = CatalogAssetType.GOV_INDICATOR.name();
    private static final Set<String> STATUSES = Set.of(
        CatalogDataProduct.STATUS_DRAFT,
        CatalogDataProduct.STATUS_PUBLISHED,
        CatalogDataProduct.STATUS_OFFLINE
    );

    private final CatalogDataProductRepository products;
    private final CatalogDataProductMemberRepository members;
    private final CatalogAssetPortalService assets;
    private final GovIndicatorDefinitionRepository indicators;
    private final SvcApiRepository apis;

    private final ProductSharingService sharing;

    public CatalogDataProductService(
        CatalogDataProductRepository products,
        CatalogDataProductMemberRepository members,
        CatalogAssetPortalService assets,
        GovIndicatorDefinitionRepository indicators,
        SvcApiRepository apis, ProductSharingService sharing
    ) {
        this.products = products;
        this.members = members;
        this.assets = assets;
        this.indicators = indicators;
        this.apis = apis;
        this.sharing = sharing;
    }

    @Transactional(readOnly = true)
    public ProductPage list(String keyword, String status, int page, int size) {
        String statusFilter = StringUtils.hasText(status) ? requireStatus(status) : null;
        String pattern = StringUtils.hasText(keyword) ? "%" + keyword.trim().toLowerCase(Locale.ROOT) + "%" : null;
        PageRequest pageable = PageRequest.of(
            Math.max(0, page),
            Math.max(1, Math.min(size, MAX_PAGE_SIZE)),
            Sort.by(Sort.Direction.DESC, "lastModifiedDate").and(Sort.by("name"))
        );
        Page<CatalogDataProduct> result = products.search(pattern, statusFilter, pageable);
        Map<UUID, int[]> counts = new HashMap<>();
        if (!result.isEmpty()) {
            List<UUID> ids = result.getContent().stream().map(CatalogDataProduct::getId).toList();
            for (Object[] row : members.countByProduct(ids)) {
                int[] pair = counts.computeIfAbsent((UUID) row[0], ignored -> new int[2]);
                pair[INDICATOR_TYPE.equals(row[1]) ? 1 : 0] += ((Number) row[2]).intValue();
            }
        }
        List<ProductSummary> content = result
            .getContent()
            .stream()
            .map(product -> {
                int[] pair = counts.getOrDefault(product.getId(), new int[2]);
                return summary(product, pair[0], pair[1]);
            })
            .toList();
        return new ProductPage(content, result.getTotalElements());
    }

    @Transactional(readOnly = true)
    public ProductDetail detail(UUID id, String activeDept) {
        return detail(requireProduct(id), activeDept);
    }

    public ProductDetail create(ProductRequest request, String activeDept) {
        CatalogDataProduct product = new CatalogDataProduct();
        product.setCode(requireNewCode(request.code()));
        applyFields(product, request);
        product.setStatus(CatalogDataProduct.STATUS_DRAFT);
        CatalogDataProduct saved = products.save(product);
        replaceMembers(saved.getId(), request, List.of(), activeDept);
        return detail(saved, activeDept);
    }

    public ProductDetail update(UUID id, ProductRequest request, String activeDept) {
        CatalogDataProduct product = lockProduct(id);
        if (StringUtils.hasText(request.code())) {
            String code = request.code().trim();
            if (product.getCode() == null) {
                product.setCode(requireNewCode(code));
            } else if (!product.getCode().equals(code)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "产品编码创建后不能修改");
            }
        }
        String previousLevel = product.getClassification();
        applyFields(product, request);
        List<CatalogDataProductMember> existing = members.findByProductIdOrderBySortOrderAsc(id);
        boolean changed = replaceMembers(id, request, existing, activeDept);
        if (CatalogDataProduct.STATUS_PUBLISHED.equals(product.getStatus()) && assetCount(id) == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已发布的数据产品至少保留一个成员资产");
        }
        if (CatalogDataProduct.STATUS_PUBLISHED.equals(product.getStatus()) && (changed || !java.util.Objects.equals(previousLevel, product.getClassification()))) {
            sharing.publish(product, activeDept, SharingApproval.Action.CHANGE_MEMBERS);
        }
        return detail(products.save(product), activeDept);
    }

    public ProductDetail publish(UUID id, String activeDept) {
        CatalogDataProduct product = lockProduct(id);
        if (CatalogDataProduct.STATUS_PUBLISHED.equals(product.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "数据产品已发布");
        }
        if (!StringUtils.hasText(product.getCode())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "请先填写产品编码再发布");
        }
        if (assetCount(id) == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "至少需要一个成员资产才能发布");
        }
        sharing.publish(product, activeDept, SharingApproval.Action.PUBLISH);
        product.setStatus(CatalogDataProduct.STATUS_PUBLISHED);
        return detail(products.save(product), activeDept);
    }

    public ProductDetail offline(UUID id, String activeDept) {
        CatalogDataProduct product = lockProduct(id);
        if (!CatalogDataProduct.STATUS_PUBLISHED.equals(product.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "只有已发布的数据产品可以下线");
        }
        sharing.offline(id);
        product.setStatus(CatalogDataProduct.STATUS_OFFLINE);
        return detail(products.save(product), activeDept);
    }

    public void delete(UUID id) {
        CatalogDataProduct product = lockProduct(id);
        if (CatalogDataProduct.STATUS_PUBLISHED.equals(product.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已发布的数据产品请先下线再删除");
        }
        members.deleteByProductId(id);
        products.delete(product);
    }

    private void applyFields(CatalogDataProduct product, ProductRequest request) {
        if (!StringUtils.hasText(request.name())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写产品名称");
        }
        product.setName(bounded(request.name(), 128, "产品名称"));
        product.setOwnerDept(optional(request.ownerDept(), 64, "负责部门"));
        product.setFreshnessSla(optional(request.freshnessSla(), 64, "刷新 SLA"));
        product.setDescription(optional(request.description(), 2048, "描述"));
        product.setClassification(normalizeLevel(request.classification()));
    }

    /**
     * Members already on the product are kept as stored, so an asset the editor cannot see (or that was deleted)
     * does not block saving; only newly added ids are resolved and must exist.
     */
    private boolean replaceMembers(UUID productId, ProductRequest request, List<CatalogDataProductMember> existing, String activeDept) {
        List<UUID> assetIds = distinct(request.assetIds());
        List<UUID> indicatorIds = distinct(request.indicatorIds());
        if (assetIds.size() + indicatorIds.size() > MAX_MEMBERS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "成员资产和核心指标合计不能超过 " + MAX_MEMBERS + " 个");
        }
        Map<String, CatalogDataProductMember> kept = new HashMap<>();
        for (CatalogDataProductMember member : existing) {
            kept.put(memberKey(INDICATOR_TYPE.equals(member.getAssetType()), member.getRefId()), member);
        }
        List<CatalogDataProductMember> next = new ArrayList<>();
        Map<String, String> issuedCodes = new HashMap<>();
        if (request.sharing() != null && !request.sharing().isEmpty()) {
            for (SvcApi api : apis.findByProductId(productId)) {
                issuedCodes.put(api.getMemberAssetType() + "/" + api.getMemberAssetKey(), api.getCode());
            }
        }
        boolean changed = false;
        for (UUID assetId : assetIds) {
            CatalogDataProductMember member = kept.remove(memberKey(false, assetId));
            if (member == null) {
                member = newAssetMember(productId, assetId, activeDept);
                changed = true;
            }
            MemberSharing config = request.sharing() == null ? null : request.sharing().get(assetId);
            if (config != null) {
                String issued = issuedCodes.get(member.getAssetType() + "/" + member.getAssetKey());
                if (issued != null && config.apiCode() != null && !issued.equals(config.apiCode())) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "已生成的接口编码不能更改：" + issued);
                }
                String code = issued != null ? issued : config.apiCode();
                String[] fields = config.fields() == null ? null : config.fields().toArray(String[]::new);
                changed |= !java.util.Arrays.equals(member.getSharedFields(), fields)
                    || !java.util.Objects.equals(member.getSortColumn(), config.sortColumn())
                    || !java.util.Objects.equals(member.getApiCode(), code);
                member.configureSharing(fields, config.sortColumn(), code);
            }
            next.add(member);
        }
        for (UUID indicatorId : indicatorIds) {
            CatalogDataProductMember member = kept.remove(memberKey(true, indicatorId));
            next.add(member != null ? member : newIndicatorMember(productId, indicatorId));
        }
        if (!kept.isEmpty()) {
            members.deleteAll(kept.values());
            members.flush();
        }
        for (int i = 0; i < next.size(); i++) {
            next.get(i).setSortOrder(i);
        }
        members.saveAll(next);
        return changed || kept.values().stream().anyMatch(m -> !INDICATOR_TYPE.equals(m.getAssetType()));
    }

    private CatalogDataProductMember newAssetMember(UUID productId, UUID assetId, String activeDept) {
        AssetSummary asset = assets.getAsset(assetId, activeDept).asset();
        return new CatalogDataProductMember(productId, asset.assetType(), asset.assetKey(), assetId, 0);
    }

    private CatalogDataProductMember newIndicatorMember(UUID productId, UUID indicatorId) {
        GovIndicatorDefinition indicator = indicators
            .findById(indicatorId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "核心指标不存在：" + indicatorId));
        return new CatalogDataProductMember(
            productId,
            INDICATOR_TYPE,
            CatalogAssetKey.codeAsset(CatalogAssetType.GOV_INDICATOR, "default", indicator.getCode()),
            indicatorId,
            0
        );
    }

    private ProductDetail detail(CatalogDataProduct product, String activeDept) {
        List<CatalogDataProductMember> rows = members.findByProductIdOrderBySortOrderAsc(product.getId());
        List<AssetMember> assetMembers = new ArrayList<>();
        List<IndicatorMember> indicatorMembers = new ArrayList<>();
        Map<UUID, String> datasetNames = new LinkedHashMap<>();
        List<String> levels = new ArrayList<>();
        for (CatalogDataProductMember row : rows) {
            if (INDICATOR_TYPE.equals(row.getAssetType())) {
                IndicatorMember indicator = indicators
                    .findById(row.getRefId())
                    .map(found -> new IndicatorMember(row.getRefId(), found.getCode(), found.getName(), levelCode(found.getDataLevel()), found.getStatus(), true))
                    .orElseGet(() -> new IndicatorMember(row.getRefId(), null, null, null, null, false));
                indicatorMembers.add(indicator);
                levels.add(indicator.classification());
                continue;
            }
            AssetMember asset = resolveAsset(row, activeDept, datasetNames);
            assetMembers.add(asset);
            levels.add(asset.classification());
        }
        List<ProductApi> productApis = datasetNames.isEmpty()
            ? List.of()
            : apis
                .findByDatasetIdIn(datasetNames.keySet())
                .stream()
                .sorted((a, b) -> String.valueOf(a.getCode()).compareTo(String.valueOf(b.getCode())))
                .map(api -> toProductApi(api, datasetNames.get(api.getDatasetId()), product.getId()))
                .toList();
        return new ProductDetail(
            summary(product, assetMembers.size(), indicatorMembers.size()),
            assetMembers,
            indicatorMembers,
            highestLevel(levels),
            productApis
        );
    }

    /** An asset that was deleted or is not visible to the viewer is listed as unavailable instead of failing the page. */
    private AssetMember resolveAsset(CatalogDataProductMember row, String activeDept, Map<UUID, String> datasetNames) {
        AssetSummary asset = assets.findVisibleAsset(row.getRefId(), activeDept).orElse(null);
        if (asset == null) {
            return new AssetMember(row.getRefId(), row.getAssetType(), null, null, null, null, false, null, null, null);
        }
        if (asset.legacyDatasetId() != null) {
            datasetNames.putIfAbsent(asset.legacyDatasetId(), asset.displayName());
        }
        return new AssetMember(
            row.getRefId(),
            row.getAssetType(),
            asset.displayName(),
            asset.warehouseLayer(),
            levelCode(asset.classification()),
            asset.ownerDept(),
            true, row.getSharedFields(), row.getSortColumn(), row.getApiCode()
        );
    }

    private static ProductApi toProductApi(SvcApi api, String datasetName, UUID productId) {
        return new ProductApi(
            api.getId(),
            api.getCode(),
            api.getName(),
            api.getStatus(),
            levelCode(api.getClassification()),
            ApiCatalogService.dataApiPath(api.getCode()),
            datasetName, productId.equals(api.getProductId())
        );
    }

    private long assetCount(UUID productId) {
        return members.countByProductIdAndAssetTypeNot(productId, INDICATOR_TYPE);
    }

    private CatalogDataProduct lockProduct(UUID id) {
        return products.lockById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据产品不存在"));
    }

    private CatalogDataProduct requireProduct(UUID id) {
        return products.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据产品不存在"));
    }

    private String requireNewCode(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写产品编码");
        }
        String code = raw.trim();
        if (!CODE_PATTERN.matcher(code).matches()) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "产品编码格式不正确：字母或数字开头，可含字母、数字、下划线、点和短横线，2～64 位"
            );
        }
        if (products.existsByCodeIgnoreCase(code)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "产品编码已存在：" + code);
        }
        return code;
    }

    private static String requireStatus(String raw) {
        String status = raw.trim().toUpperCase(Locale.ROOT);
        if (!STATUSES.contains(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "未知的产品状态：" + raw);
        }
        return status;
    }

    /** Data level is optional (D1 of F6, 2026-11-02 decision); when given it must be one of the four standard levels. */
    private static String normalizeLevel(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        DataSecurityLevel level = DataSecurityLevel.parse(raw);
        if (level == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "无法识别的密级：" + raw);
        }
        return level.code();
    }

    /** Display code of a stored level; values outside the standard levels are shown as not set. */
    private static String levelCode(String raw) {
        DataSecurityLevel level = DataSecurityLevel.parse(raw);
        return level == null ? null : level.code();
    }

    private static String highestLevel(List<String> codes) {
        DataSecurityLevel highest = SecurityLevelCatalog.maxDataLevel(codes.stream().filter(StringUtils::hasText).toList());
        return highest == null ? null : highest.code();
    }

    private static ProductSummary summary(CatalogDataProduct product, int assetCount, int indicatorCount) {
        return new ProductSummary(
            product.getId(),
            product.getCode(),
            product.getName(),
            product.getOwnerDept(),
            product.getClassification(),
            product.getStatus(),
            product.getFreshnessSla(),
            product.getDescription(),
            assetCount,
            indicatorCount,
            product.getLastModifiedDate()
        );
    }

    private static String memberKey(boolean indicator, UUID refId) {
        return (indicator ? "I:" : "A:") + refId;
    }

    private static List<UUID> distinct(List<UUID> ids) {
        if (ids == null) {
            return List.of();
        }
        return List.copyOf(new LinkedHashSet<>(ids.stream().filter(java.util.Objects::nonNull).toList()));
    }

    private static String optional(String raw, int max, String label) {
        return StringUtils.hasText(raw) ? bounded(raw, max, label) : null;
    }

    private static String bounded(String raw, int max, String label) {
        String value = raw.trim();
        if (value.length() > max) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, label + "不能超过 " + max + " 个字符");
        }
        return value;
    }

    public record ProductRequest(
        String code,
        String name,
        String ownerDept,
        String classification,
        String freshnessSla,
        String description,
        List<UUID> assetIds,
        List<UUID> indicatorIds,
        Map<UUID, MemberSharing> sharing
    ) {}

    public record MemberSharing(List<String> fields, String sortColumn, String apiCode) {}

    public record ProductSummary(
        UUID id,
        String code,
        String name,
        String ownerDept,
        String classification,
        String status,
        String freshnessSla,
        String description,
        int assetCount,
        int indicatorCount,
        Instant lastModifiedDate
    ) {}

    public record ProductPage(List<ProductSummary> content, long total) {}

    /** {@code available} is false when the asset was deleted or the viewer may not see it. */
    public record AssetMember(
        UUID id,
        String assetType,
        String name,
        String warehouseLayer,
        String classification,
        String ownerDept,
        boolean available, String[] sharedFields, String sortColumn, String apiCode
    ) {}

    public record IndicatorMember(UUID id, String code, String name, String classification, String status, boolean available) {}

    /** A data API serving one of the product's member datasets; {@code externalPath} is its address for external apps. */
    public record ProductApi(
        UUID id,
        String code,
        String name,
        String status,
        String classification,
        String externalPath,
        String datasetName, boolean sharedByProduct
    ) {}

    /** {@code memberMaxLevel} is the highest level among visible members, for reference only. */
    public record ProductDetail(
        ProductSummary product,
        List<AssetMember> assets,
        List<IndicatorMember> indicators,
        String memberMaxLevel,
        List<ProductApi> apis
    ) {}
}
