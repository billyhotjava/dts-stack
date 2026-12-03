package com.yuzhi.dts.platform.service.catalog;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.domain.catalog.CatalogAssetCustomAttrValue;
import com.yuzhi.dts.platform.domain.catalog.CatalogAssetRelationInstance;
import com.yuzhi.dts.platform.domain.catalog.CatalogMetamodelAttribute;
import com.yuzhi.dts.platform.domain.catalog.CatalogMetamodelRelation;
import com.yuzhi.dts.platform.domain.catalog.CatalogMetamodelType;
import com.yuzhi.dts.platform.repository.catalog.CatalogAssetCustomAttrValueRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogAssetRelationInstanceRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMetamodelAttributeRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMetamodelRelationRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMetamodelTypeRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional
public class CatalogMetamodelService {

    public static final String DEFAULT_ASSET_TYPE_CODE = "TABLE";

    public static final Set<String> VALID_CATEGORIES = Set.of("TECHNICAL", "BUSINESS", "OPERATIONAL");
    public static final Set<String> VALID_VALUE_TYPES = Set.of("STRING", "NUMBER", "BOOLEAN", "DATE", "ENUM", "REF");
    public static final Set<String> VALID_CARDINALITIES = Set.of("ONE_TO_ONE", "ONE_TO_MANY", "MANY_TO_ONE", "MANY_TO_MANY");

    private static final Pattern CODE_PATTERN = Pattern.compile("^[A-Z][A-Z0-9_\\-]{0,63}$");
    private static final Pattern ATTR_KEY_PATTERN = Pattern.compile("^[A-Za-z][A-Za-z0-9_\\-\\.]{0,63}$");
    private static final int MAX_IMPACT_DEPTH = 10;

    private final CatalogMetamodelTypeRepository typeRepo;
    private final CatalogMetamodelAttributeRepository attributeRepo;
    private final CatalogMetamodelRelationRepository relationRepo;
    private final CatalogAssetCustomAttrValueRepository attrValueRepo;
    private final CatalogAssetRelationInstanceRepository relationInstanceRepo;
    private final ObjectMapper objectMapper;
    private final AuditService auditService;
    private final CatalogAssetPortalService assetPortal;

    public CatalogMetamodelService(
        CatalogMetamodelTypeRepository typeRepo,
        CatalogMetamodelAttributeRepository attributeRepo,
        CatalogMetamodelRelationRepository relationRepo,
        CatalogAssetCustomAttrValueRepository attrValueRepo,
        CatalogAssetRelationInstanceRepository relationInstanceRepo,
        ObjectMapper objectMapper,
        AuditService auditService,
        CatalogAssetPortalService assetPortal
    ) {
        this.typeRepo = typeRepo;
        this.attributeRepo = attributeRepo;
        this.relationRepo = relationRepo;
        this.attrValueRepo = attrValueRepo;
        this.relationInstanceRepo = relationInstanceRepo;
        this.objectMapper = objectMapper;
        this.auditService = auditService;
        this.assetPortal = assetPortal;
    }

    public record TypeRequest(
        String code,
        String name,
        String category,
        String parentTypeCode,
        String description,
        Boolean enabled
    ) {}

    public record AttributeRequest(
        String typeCode,
        String attrKey,
        String attrName,
        String valueType,
        Boolean required,
        String enumOptionsJson,
        String defaultValue,
        String description,
        Integer sortOrder,
        Boolean enabled
    ) {}

    public record RelationRequest(
        String code,
        String name,
        String sourceTypeCode,
        String targetTypeCode,
        String cardinality,
        Boolean directional,
        String description,
        Boolean enabled
    ) {}

    public record AssetCustomAttributesRequest(
        String typeCode,
        Map<String, Object> values
    ) {}

    public record AssetCustomAttributesView(
        UUID assetId,
        String typeCode,
        List<CatalogMetamodelAttribute> definitions,
        Map<String, Object> values,
        List<CatalogAssetCustomAttrValue> items
    ) {}

    public record RelationInstanceRequest(
        String relationCode,
        UUID sourceAssetId,
        UUID targetAssetId,
        String sourceTypeCode,
        String targetTypeCode,
        String propertiesJson
    ) {}

    public record CustomRelationView(
        UUID id,
        String relationCode,
        String relationName,
        UUID sourceAssetId,
        UUID targetAssetId,
        String sourceTypeCode,
        String targetTypeCode,
        String cardinality,
        boolean directional,
        String directionRelativeToAsset,
        String propertiesJson,
        String createdBy,
        Instant createdAt
    ) {}

    public record ImpactNode(
        UUID assetId,
        String typeCode,
        int hop,
        String relationDirection
    ) {}

    public record ImpactEdge(
        UUID instanceId,
        String relationCode,
        String relationName,
        UUID sourceAssetId,
        UUID targetAssetId,
        String sourceTypeCode,
        String targetTypeCode,
        boolean directional,
        String propertiesJson,
        int hop
    ) {}

    public record ImpactGraphResult(
        UUID rootAssetId,
        int maxDepth,
        String direction,
        List<ImpactNode> nodes,
        List<ImpactEdge> edges
    ) {}

    // -------------------------------------------------------------------------
    // Metamodel Types CRUD
    // -------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<CatalogMetamodelType> listTypes(String category, Boolean enabledOnly) {
        String normalizedCategory = trimToNull(category);
        List<CatalogMetamodelType> items;
        if (normalizedCategory != null && !"ALL".equalsIgnoreCase(normalizedCategory)) {
            items = typeRepo.findByCategoryOrderByBuiltinDescCodeAsc(normalizeUpper(normalizedCategory));
        } else if (Boolean.TRUE.equals(enabledOnly)) {
            items = typeRepo.findByEnabledTrueOrderByBuiltinDescCategoryAscCodeAsc();
        } else {
            items = typeRepo.findAllByOrderByBuiltinDescCategoryAscCodeAsc();
        }
        if (Boolean.TRUE.equals(enabledOnly)) {
            return items.stream().filter(CatalogMetamodelType::isEnabled).toList();
        }
        return items;
    }

    @Transactional(readOnly = true)
    public CatalogMetamodelType getType(UUID id) {
        return typeRepo
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "元模型类型不存在"));
    }

    public CatalogMetamodelType createType(TypeRequest req, String actor) {
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        String code = requireValidCode(req.code(), "元模型类型编码");
        String name = requireNonBlank(req.name(), "元模型类型名称", 128);
        String category = requireCategory(req.category());
        String parentCode = normalizeOptionalCode(req.parentTypeCode());

        if (typeRepo.existsByCode(code)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "元模型类型编码已存在: " + code);
        }
        if (parentCode != null) {
            ensureParentValidAndAcyclic(code, parentCode);
        }

        CatalogMetamodelType entity = new CatalogMetamodelType();
        entity.setId(UUID.randomUUID());
        entity.setCode(code);
        entity.setName(name);
        entity.setCategory(category);
        entity.setParentTypeCode(parentCode);
        entity.setDescription(trimToNull(req.description()));
        entity.setBuiltin(false);
        entity.setEnabled(req.enabled() == null || req.enabled());
        entity.setCreatedBy(resolveActor(actor));
        entity.setLastModifiedBy(resolveActor(actor));
        Instant now = Instant.now();
        entity.setCreatedDate(now);
        entity.setLastModifiedDate(now);

        CatalogMetamodelType saved = typeRepo.save(entity);
        audit("CATALOG_METAMODEL_TYPE_CREATE", saved.getCode(), Map.of("summary", "新增元模型类型：" + saved.getName(), "code", saved.getCode()));
        return saved;
    }

    public CatalogMetamodelType updateType(UUID id, TypeRequest req, String actor) {
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        CatalogMetamodelType existing = getType(id);
        String targetCode = existing.getCode();
        if (StringUtils.hasText(req.code())) {
            String requestedCode = requireValidCode(req.code(), "元模型类型编码");
            if (!requestedCode.equals(existing.getCode())) {
                if (existing.isBuiltin()) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "内置元模型类型编码不可修改");
                }
                if (
                    typeRepo.existsByParentTypeCode(existing.getCode()) ||
                    attributeRepo.existsByTypeCode(existing.getCode()) ||
                    relationRepo.existsBySourceTypeCodeOrTargetTypeCode(existing.getCode(), existing.getCode())
                ) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "该元模型类型已被子类型、属性或关系引用，编码不可修改");
                }
                if (typeRepo.existsByCode(requestedCode)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "元模型类型编码已存在: " + requestedCode);
                }
                targetCode = requestedCode;
            }
        }

        String name = StringUtils.hasText(req.name()) ? requireNonBlank(req.name(), "元模型类型名称", 128) : existing.getName();
        String category = StringUtils.hasText(req.category()) ? requireCategory(req.category()) : existing.getCategory();
        String parentCode = req.parentTypeCode() != null ? normalizeOptionalCode(req.parentTypeCode()) : existing.getParentTypeCode();
        if (parentCode != null) {
            ensureParentValidAndAcyclic(targetCode, parentCode);
        }

        existing.setCode(targetCode);
        existing.setName(name);
        existing.setCategory(category);
        existing.setParentTypeCode(parentCode);
        if (req.description() != null) {
            existing.setDescription(trimToNull(req.description()));
        }
        if (req.enabled() != null) {
            existing.setEnabled(req.enabled());
        }
        existing.setLastModifiedBy(resolveActor(actor));
        existing.setLastModifiedDate(Instant.now());

        CatalogMetamodelType saved = typeRepo.save(existing);
        audit("CATALOG_METAMODEL_TYPE_UPDATE", saved.getCode(), Map.of("summary", "更新元模型类型：" + saved.getName(), "code", saved.getCode()));
        return saved;
    }

    public void deleteType(UUID id, String actor) {
        CatalogMetamodelType existing = getType(id);
        if (existing.isBuiltin()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "内置元模型类型不允许删除: " + existing.getCode());
        }
        if (typeRepo.existsByParentTypeCode(existing.getCode())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该元模型类型存在子类型，无法删除");
        }
        if (attributeRepo.existsByTypeCode(existing.getCode())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该元模型类型下存在属性定义，请先清理属性");
        }
        if (relationRepo.existsBySourceTypeCodeOrTargetTypeCode(existing.getCode(), existing.getCode())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该元模型类型仍被关系定义引用，请先清理关系");
        }
        typeRepo.delete(existing);
        audit("CATALOG_METAMODEL_TYPE_DELETE", existing.getCode(), Map.of("summary", "删除元模型类型：" + existing.getName(), "actor", resolveActor(actor)));
    }

    // -------------------------------------------------------------------------
    // Metamodel Attributes CRUD
    // -------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<CatalogMetamodelAttribute> listAttributes(String typeCode, Boolean enabledOnly) {
        String normalizedType = normalizeOptionalCode(typeCode);
        List<CatalogMetamodelAttribute> items;
        if (normalizedType != null) {
            items = Boolean.TRUE.equals(enabledOnly)
                ? attributeRepo.findByTypeCodeAndEnabledTrueOrderBySortOrderAscAttrKeyAsc(normalizedType)
                : attributeRepo.findByTypeCodeOrderBySortOrderAscAttrKeyAsc(normalizedType);
        } else {
            items = attributeRepo.findAllByOrderByTypeCodeAscSortOrderAscAttrKeyAsc();
            if (Boolean.TRUE.equals(enabledOnly)) {
                items = items.stream().filter(CatalogMetamodelAttribute::isEnabled).toList();
            }
        }
        return items;
    }

    public CatalogMetamodelAttribute createAttribute(AttributeRequest req, String actor) {
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        String typeCode = requireExistingTypeCode(req.typeCode(), "所属元模型类型");
        String attrKey = requireValidAttrKey(req.attrKey());
        String attrName = requireNonBlank(req.attrName(), "属性名称", 128);
        String valueType = requireValueType(req.valueType());
        if (attributeRepo.existsByTypeCodeAndAttrKey(typeCode, attrKey)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该元模型类型下已存在同名属性键: " + attrKey);
        }

        List<String> enumOptions = validateAndParseEnumOptions(valueType, req.enumOptionsJson());
        String canonicalEnumJson = enumOptions == null ? null : writeJson(enumOptions);
        String defaultValue = trimToNull(req.defaultValue());
        if (defaultValue != null) {
            validateTypedValue(attrKey, attrName, valueType, enumOptions, defaultValue);
        }

        CatalogMetamodelAttribute entity = new CatalogMetamodelAttribute();
        entity.setId(UUID.randomUUID());
        entity.setTypeCode(typeCode);
        entity.setAttrKey(attrKey);
        entity.setAttrName(attrName);
        entity.setValueType(valueType);
        entity.setRequired(Boolean.TRUE.equals(req.required()));
        entity.setEnumOptionsJson(canonicalEnumJson);
        entity.setDefaultValue(defaultValue);
        entity.setDescription(trimToNull(req.description()));
        entity.setSortOrder(req.sortOrder() == null ? 0 : req.sortOrder());
        entity.setEnabled(req.enabled() == null || req.enabled());
        entity.setCreatedBy(resolveActor(actor));
        entity.setLastModifiedBy(resolveActor(actor));
        Instant now = Instant.now();
        entity.setCreatedDate(now);
        entity.setLastModifiedDate(now);

        CatalogMetamodelAttribute saved = attributeRepo.save(entity);
        audit(
            "CATALOG_METAMODEL_ATTR_CREATE",
            saved.getTypeCode() + "." + saved.getAttrKey(),
            Map.of("summary", "新增元模型属性：" + saved.getTypeCode() + "." + saved.getAttrKey())
        );
        return saved;
    }

    public CatalogMetamodelAttribute updateAttribute(UUID id, AttributeRequest req, String actor) {
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        CatalogMetamodelAttribute existing = attributeRepo
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "元模型属性不存在"));

        String typeCode = StringUtils.hasText(req.typeCode())
            ? requireExistingTypeCode(req.typeCode(), "所属元模型类型")
            : existing.getTypeCode();
        String attrKey = StringUtils.hasText(req.attrKey())
            ? requireValidAttrKey(req.attrKey())
            : existing.getAttrKey();
        if ((!typeCode.equals(existing.getTypeCode()) || !attrKey.equals(existing.getAttrKey())) &&
            attributeRepo.existsByTypeCodeAndAttrKey(typeCode, attrKey)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该元模型类型下已存在同名属性键: " + attrKey);
        }

        String attrName = StringUtils.hasText(req.attrName())
            ? requireNonBlank(req.attrName(), "属性名称", 128)
            : existing.getAttrName();
        String valueType = StringUtils.hasText(req.valueType())
            ? requireValueType(req.valueType())
            : existing.getValueType();
        String rawEnumOptions = req.enumOptionsJson() != null ? req.enumOptionsJson() : existing.getEnumOptionsJson();
        List<String> enumOptions = validateAndParseEnumOptions(valueType, rawEnumOptions);
        String canonicalEnumJson = enumOptions == null ? null : writeJson(enumOptions);

        String defaultValue = req.defaultValue() != null ? trimToNull(req.defaultValue()) : existing.getDefaultValue();
        if (defaultValue != null) {
            validateTypedValue(attrKey, attrName, valueType, enumOptions, defaultValue);
        }

        existing.setTypeCode(typeCode);
        existing.setAttrKey(attrKey);
        existing.setAttrName(attrName);
        existing.setValueType(valueType);
        if (req.required() != null) {
            existing.setRequired(req.required());
        }
        existing.setEnumOptionsJson(canonicalEnumJson);
        existing.setDefaultValue(defaultValue);
        if (req.description() != null) {
            existing.setDescription(trimToNull(req.description()));
        }
        if (req.sortOrder() != null) {
            existing.setSortOrder(req.sortOrder());
        }
        if (req.enabled() != null) {
            existing.setEnabled(req.enabled());
        }
        existing.setLastModifiedBy(resolveActor(actor));
        existing.setLastModifiedDate(Instant.now());

        CatalogMetamodelAttribute saved = attributeRepo.save(existing);
        audit(
            "CATALOG_METAMODEL_ATTR_UPDATE",
            saved.getTypeCode() + "." + saved.getAttrKey(),
            Map.of("summary", "更新元模型属性：" + saved.getTypeCode() + "." + saved.getAttrKey())
        );
        return saved;
    }

    public void deleteAttribute(UUID id, String actor) {
        CatalogMetamodelAttribute existing = attributeRepo
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "元模型属性不存在"));
        attributeRepo.delete(existing);
        audit(
            "CATALOG_METAMODEL_ATTR_DELETE",
            existing.getTypeCode() + "." + existing.getAttrKey(),
            Map.of("summary", "删除元模型属性：" + existing.getTypeCode() + "." + existing.getAttrKey(), "actor", resolveActor(actor))
        );
    }

    // -------------------------------------------------------------------------
    // Metamodel Relations CRUD
    // -------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<CatalogMetamodelRelation> listRelations(String typeCode, Boolean enabledOnly) {
        String normalizedType = normalizeOptionalCode(typeCode);
        List<CatalogMetamodelRelation> items = normalizedType != null
            ? relationRepo.findBySourceTypeCodeOrTargetTypeCodeOrderByCodeAsc(normalizedType, normalizedType)
            : relationRepo.findAllByOrderByCodeAsc();
        if (Boolean.TRUE.equals(enabledOnly)) {
            return items.stream().filter(CatalogMetamodelRelation::isEnabled).toList();
        }
        return items;
    }

    public CatalogMetamodelRelation createRelation(RelationRequest req, String actor) {
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        String code = requireValidCode(req.code(), "元模型关系编码");
        String name = requireNonBlank(req.name(), "元模型关系名称", 128);
        String sourceTypeCode = requireExistingTypeCode(req.sourceTypeCode(), "源元模型类型");
        String targetTypeCode = requireExistingTypeCode(req.targetTypeCode(), "目标元模型类型");
        String cardinality = requireCardinality(req.cardinality());

        if (relationRepo.existsByCode(code)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "元模型关系编码已存在: " + code);
        }

        CatalogMetamodelRelation entity = new CatalogMetamodelRelation();
        entity.setId(UUID.randomUUID());
        entity.setCode(code);
        entity.setName(name);
        entity.setSourceTypeCode(sourceTypeCode);
        entity.setTargetTypeCode(targetTypeCode);
        entity.setCardinality(cardinality);
        entity.setDirectional(req.directional() == null || req.directional());
        entity.setDescription(trimToNull(req.description()));
        entity.setEnabled(req.enabled() == null || req.enabled());
        entity.setCreatedBy(resolveActor(actor));
        entity.setLastModifiedBy(resolveActor(actor));
        Instant now = Instant.now();
        entity.setCreatedDate(now);
        entity.setLastModifiedDate(now);

        CatalogMetamodelRelation saved = relationRepo.save(entity);
        audit(
            "CATALOG_METAMODEL_RELATION_CREATE",
            saved.getCode(),
            Map.of("summary", "新增元模型关系：" + saved.getName(), "code", saved.getCode())
        );
        return saved;
    }

    public CatalogMetamodelRelation updateRelation(UUID id, RelationRequest req, String actor) {
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        CatalogMetamodelRelation existing = relationRepo
            .findForUpdateById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "元模型关系不存在"));

        String code = existing.getCode();
        if (StringUtils.hasText(req.code())) {
            String requestedCode = requireValidCode(req.code(), "元模型关系编码");
            if (!requestedCode.equals(existing.getCode())) {
                if (relationInstanceRepo.existsByRelationCode(existing.getCode())) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "该关系已存在资产关联实例，编码不可修改");
                }
                if (relationRepo.existsByCode(requestedCode)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "元模型关系编码已存在: " + requestedCode);
                }
                code = requestedCode;
            }
        }

        String name = StringUtils.hasText(req.name())
            ? requireNonBlank(req.name(), "元模型关系名称", 128)
            : existing.getName();
        String sourceTypeCode = StringUtils.hasText(req.sourceTypeCode())
            ? requireExistingTypeCode(req.sourceTypeCode(), "源元模型类型")
            : existing.getSourceTypeCode();
        String targetTypeCode = StringUtils.hasText(req.targetTypeCode())
            ? requireExistingTypeCode(req.targetTypeCode(), "目标元模型类型")
            : existing.getTargetTypeCode();
        String cardinality = StringUtils.hasText(req.cardinality())
            ? requireCardinality(req.cardinality())
            : existing.getCardinality();
        boolean directional = req.directional() == null ? existing.isDirectional() : req.directional();
        if (!cardinality.equals(existing.getCardinality()) || directional != existing.isDirectional()) {
            requireCompatibleRelationInstances(existing.getCode(), cardinality, directional);
        }

        existing.setCode(code);
        existing.setName(name);
        existing.setSourceTypeCode(sourceTypeCode);
        existing.setTargetTypeCode(targetTypeCode);
        existing.setCardinality(cardinality);
        existing.setDirectional(directional);
        if (req.description() != null) {
            existing.setDescription(trimToNull(req.description()));
        }
        if (req.enabled() != null) {
            existing.setEnabled(req.enabled());
        }
        existing.setLastModifiedBy(resolveActor(actor));
        existing.setLastModifiedDate(Instant.now());

        CatalogMetamodelRelation saved = relationRepo.save(existing);
        audit(
            "CATALOG_METAMODEL_RELATION_UPDATE",
            saved.getCode(),
            Map.of("summary", "更新元模型关系：" + saved.getName(), "code", saved.getCode())
        );
        return saved;
    }

    public void deleteRelation(UUID id, String actor) {
        CatalogMetamodelRelation existing = relationRepo
            .findForUpdateById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "元模型关系不存在"));
        if (relationInstanceRepo.existsByRelationCode(existing.getCode())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该元模型关系已被资产实例引用，请先解除关联");
        }
        relationRepo.delete(existing);
        audit(
            "CATALOG_METAMODEL_RELATION_DELETE",
            existing.getCode(),
            Map.of("summary", "删除元模型关系：" + existing.getName(), "actor", resolveActor(actor))
        );
    }

    // -------------------------------------------------------------------------
    // Asset Custom Attributes (State-Pull Validation + Read/Write)
    // -------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public Map<String, Object> validateCustomAttributes(String typeCode, Map<String, Object> attrs) {
        String normalizedTypeCode = normalizeOptionalCode(typeCode);
        if (normalizedTypeCode == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "元模型类型编码不能为空");
        }
        CatalogMetamodelType type = typeRepo
            .findByCode(normalizedTypeCode)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "元模型类型不存在: " + normalizedTypeCode));
        if (!type.isEnabled()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "元模型类型已停用: " + normalizedTypeCode);
        }

        Map<String, CatalogMetamodelAttribute> activeDefs = resolveActiveAttributesByKey(type);
        Map<String, Object> submitted = attrs == null ? Map.of() : attrs;

        for (String key : submitted.keySet()) {
            if (!activeDefs.containsKey(key)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "未定义的元模型属性键: " + key);
            }
        }

        Map<String, Object> validated = new LinkedHashMap<>();
        for (CatalogMetamodelAttribute def : activeDefs.values()) {
            Object raw = submitted.get(def.getAttrKey());
            if (isEmptyAttributeValue(raw)) {
                if (def.isRequired()) {
                    throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "缺少必填元模型属性: " + def.getAttrKey() + "（" + def.getAttrName() + "）"
                    );
                }
                continue;
            }
            List<String> enumOptions = "ENUM".equals(def.getValueType()) ? parseEnumOptionsOrEmpty(def.getEnumOptionsJson()) : null;
            Object coerced = validateTypedValue(def.getAttrKey(), def.getAttrName(), def.getValueType(), enumOptions, raw);
            validated.put(def.getAttrKey(), coerced);
        }
        return validated;
    }

    @Transactional(readOnly = true)
    public AssetCustomAttributesView getAssetCustomAttributes(UUID assetId, String typeCode, String activeDept) {
        requireAssetAccess(assetId, activeDept, false);
        return readAssetCustomAttributes(assetId, typeCode);
    }

    private AssetCustomAttributesView readAssetCustomAttributes(UUID assetId, String typeCode) {
        if (assetId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "资产 ID 不能为空");
        }
        String resolvedTypeCode = normalizeOptionalCode(typeCode);
        List<CatalogAssetCustomAttrValue> existingItems;
        if (resolvedTypeCode == null) {
            List<CatalogAssetCustomAttrValue> allForAsset = attrValueRepo.findByAssetIdOrderByTypeCodeAscAttrKeyAsc(assetId);
            resolvedTypeCode = allForAsset.isEmpty() ? DEFAULT_ASSET_TYPE_CODE : allForAsset.getFirst().getTypeCode();
            final String targetType = resolvedTypeCode;
            existingItems = allForAsset.stream().filter(item -> targetType.equalsIgnoreCase(item.getTypeCode())).toList();
        } else {
            existingItems = attrValueRepo.findByAssetIdAndTypeCodeOrderByAttrKeyAsc(assetId, resolvedTypeCode);
        }

        List<CatalogMetamodelAttribute> definitions = typeRepo
            .findByCode(resolvedTypeCode)
            .map(type -> new ArrayList<>(resolveActiveAttributesByKey(type).values()))
            .orElseGet(ArrayList::new);

        Map<String, Object> values = new LinkedHashMap<>();
        for (CatalogAssetCustomAttrValue item : existingItems) {
            values.put(item.getAttrKey(), readJsonScalar(item.getValueJson()));
        }
        return new AssetCustomAttributesView(assetId, resolvedTypeCode, definitions, values, existingItems);
    }

    public AssetCustomAttributesView saveAssetCustomAttributes(
        UUID assetId,
        String typeCode,
        Map<String, Object> attrs,
        String actor,
        String activeDept
    ) {
        requireAssetAccess(assetId, activeDept, true);
        return saveAssetCustomAttributes(assetId, typeCode, attrs, actor);
    }

    // The staging approval service has already authorized the approved projection.
    AssetCustomAttributesView saveAssetCustomAttributes(
        UUID assetId,
        String typeCode,
        Map<String, Object> attrs,
        String actor
    ) {
        if (assetId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "资产 ID 不能为空");
        }
        String normalizedTypeCode = normalizeOptionalCode(typeCode);
        if (normalizedTypeCode == null) {
            normalizedTypeCode = DEFAULT_ASSET_TYPE_CODE;
        }
        Map<String, Object> validated = validateCustomAttributes(normalizedTypeCode, attrs);
        String resolvedActor = resolveActor(actor);
        Instant now = Instant.now();

        List<CatalogAssetCustomAttrValue> existingItems = attrValueRepo.findByAssetIdAndTypeCodeOrderByAttrKeyAsc(assetId, normalizedTypeCode);
        Map<String, CatalogAssetCustomAttrValue> existingByKey = new HashMap<>();
        for (CatalogAssetCustomAttrValue item : existingItems) {
            existingByKey.put(item.getAttrKey(), item);
        }

        for (Map.Entry<String, Object> entry : validated.entrySet()) {
            CatalogAssetCustomAttrValue entity = existingByKey.remove(entry.getKey());
            if (entity == null) {
                entity = new CatalogAssetCustomAttrValue();
                entity.setId(UUID.randomUUID());
                entity.setAssetId(assetId);
                entity.setTypeCode(normalizedTypeCode);
                entity.setAttrKey(entry.getKey());
            }
            entity.setValueJson(writeJson(entry.getValue()));
            entity.setUpdatedBy(resolvedActor);
            entity.setUpdatedAt(now);
            attrValueRepo.save(entity);
        }

        for (CatalogAssetCustomAttrValue stale : existingByKey.values()) {
            attrValueRepo.delete(stale);
        }

        audit(
            "CATALOG_METAMODEL_ATTR_VALUE_UPDATE",
            assetId.toString(),
            Map.of("summary", "保存资产自定义元模型属性", "assetId", assetId.toString(), "typeCode", normalizedTypeCode, "count", validated.size())
        );
        return readAssetCustomAttributes(assetId, normalizedTypeCode);
    }

    // -------------------------------------------------------------------------
    // Asset Custom Relation Instances & Impact Traversal (State-Pull)
    // -------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<CustomRelationView> listCustomRelationsForAsset(UUID assetId, String activeDept) {
        requireAssetAccess(assetId, activeDept, false);
        List<CatalogAssetRelationInstance> instances = relationInstanceRepo.findBySourceAssetIdOrTargetAssetIdOrderByCreatedAtDesc(assetId, assetId);
        if (instances.isEmpty()) {
            return List.of();
        }
        Map<String, CatalogMetamodelRelation> relationByCode = loadRelationMap();
        List<CustomRelationView> views = new ArrayList<>(instances.size());
        Map<UUID, Boolean> visible = new HashMap<>();
        visible.put(assetId, true);
        for (CatalogAssetRelationInstance inst : instances) {
            UUID neighbor = assetId.equals(inst.getSourceAssetId()) ? inst.getTargetAssetId() : inst.getSourceAssetId();
            if (neighbor == null || !visible.computeIfAbsent(neighbor, id -> assetPortal.canAccessMetamodelAsset(id, activeDept, false))) {
                continue;
            }
            CatalogMetamodelRelation rel = relationByCode.get(inst.getRelationCode());
            if (rel != null && !rel.isEnabled()) {
                continue;
            }
            views.add(toRelationView(inst, rel, assetId));
        }
        return views;
    }

    public CustomRelationView createCustomRelationInstance(UUID assetId, RelationInstanceRequest req, String actor, String activeDept) {
        if (assetId == null || req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "资产 ID 和关系参数不能为空");
        }
        String relationCode = requireValidCode(req.relationCode(), "元模型关系编码");
        CatalogMetamodelRelation relation = relationRepo
            .findForUpdateByCode(relationCode)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "元模型关系不存在: " + relationCode));
        if (!relation.isEnabled()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "元模型关系已停用: " + relationCode);
        }

        UUID sourceId = req.sourceAssetId() != null ? req.sourceAssetId() : assetId;
        UUID targetId = req.targetAssetId() != null ? req.targetAssetId() : assetId;
        if (sourceId == null || targetId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "源资产与目标资产 ID 均不能为空");
        }
        if (sourceId.equals(targetId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不允许创建指向自身的自定义关系");
        }
        if (!assetId.equals(sourceId) && !assetId.equals(targetId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "关系实例必须包含当前资产");
        }
        requireAssetAccess(sourceId, activeDept, true);
        requireAssetAccess(targetId, activeDept, true);

        String sourceType = normalizeOptionalCode(req.sourceTypeCode());
        if (sourceType == null) {
            sourceType = relation.getSourceTypeCode();
        } else if (!isTypeCompatible(sourceType, relation.getSourceTypeCode())) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "源资产类型 " + sourceType + " 与关系要求 " + relation.getSourceTypeCode() + " 不兼容"
            );
        }

        String targetType = normalizeOptionalCode(req.targetTypeCode());
        if (targetType == null) {
            targetType = relation.getTargetTypeCode();
        } else if (!isTypeCompatible(targetType, relation.getTargetTypeCode())) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "目标资产类型 " + targetType + " 与关系要求 " + relation.getTargetTypeCode() + " 不兼容"
            );
        }

        if (
            relationInstanceRepo.findByRelationCodeAndSourceAssetIdAndTargetAssetId(relationCode, sourceId, targetId).isPresent() ||
            (!relation.isDirectional() &&
                relationInstanceRepo.findByRelationCodeAndSourceAssetIdAndTargetAssetId(relationCode, targetId, sourceId).isPresent())
        ) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "相同的资产关系实例已存在");
        }
        requireAvailableRelationEndpoints(relation, sourceId, targetId);

        String propsJson = trimToNull(req.propertiesJson());
        if (propsJson != null) {
            validateJsonSyntax(propsJson, "关系扩展属性 JSON 格式非法");
        }

        CatalogAssetRelationInstance instance = new CatalogAssetRelationInstance();
        instance.setId(UUID.randomUUID());
        instance.setRelationCode(relationCode);
        instance.setSourceAssetId(sourceId);
        instance.setTargetAssetId(targetId);
        instance.setSourceTypeCode(sourceType);
        instance.setTargetTypeCode(targetType);
        instance.setPropertiesJson(propsJson);
        instance.setCreatedBy(resolveActor(actor));
        instance.setCreatedAt(Instant.now());

        CatalogAssetRelationInstance saved = relationInstanceRepo.save(instance);
        audit(
            "CATALOG_METAMODEL_RELATION_INSTANCE_CREATE",
            saved.getId().toString(),
            Map.of(
                "summary",
                "创建资产自定义关系：" + relation.getName(),
                "relationCode",
                relationCode,
                "sourceAssetId",
                sourceId.toString(),
                "targetAssetId",
                targetId.toString()
            )
        );
        return toRelationView(saved, relation, assetId);
    }

    private void requireAvailableRelationEndpoints(CatalogMetamodelRelation relation, UUID sourceId, UUID targetId) {
        String code = relation.getCode();
        String cardinality = relation.getCardinality();
        boolean sourceOccupied = uniqueSource(cardinality) && relationInstanceRepo.existsByRelationCodeAndSourceAssetId(code, sourceId);
        boolean targetOccupied = uniqueTarget(cardinality) && relationInstanceRepo.existsByRelationCodeAndTargetAssetId(code, targetId);
        boolean oppositeRoleOccupied = !relation.isDirectional() && "ONE_TO_ONE".equals(cardinality) && (
            relationInstanceRepo.existsByRelationCodeAndTargetAssetId(code, sourceId) ||
            relationInstanceRepo.existsByRelationCodeAndSourceAssetId(code, targetId)
        );
        if (sourceOccupied || targetOccupied || oppositeRoleOccupied) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "资产已存在关联，无法满足该关系定义的基数");
        }
    }

    private void requireCompatibleRelationInstances(String code, String cardinality, boolean directional) {
        Set<UUID> sources = new HashSet<>();
        Set<UUID> targets = !directional && "ONE_TO_ONE".equals(cardinality) ? sources : new HashSet<>();
        Set<UnorderedAssetPair> pairs = new HashSet<>();
        for (var ends : relationInstanceRepo.findEndpointsByRelationCode(code)) {
            UUID source = ends.getSourceAssetId();
            UUID target = ends.getTargetAssetId();
            if (
                (!directional && !pairs.add(UnorderedAssetPair.of(source, target))) ||
                (uniqueSource(cardinality) && !sources.add(source)) ||
                (uniqueTarget(cardinality) && !targets.add(target))
            ) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "已有资产关联与调整后的方向或基数冲突，请先解除冲突关联");
            }
        }
    }

    private static boolean uniqueSource(String cardinality) {
        return "ONE_TO_ONE".equals(cardinality) || "MANY_TO_ONE".equals(cardinality);
    }

    private static boolean uniqueTarget(String cardinality) {
        return "ONE_TO_ONE".equals(cardinality) || "ONE_TO_MANY".equals(cardinality);
    }

    private record UnorderedAssetPair(UUID first, UUID second) {
        static UnorderedAssetPair of(UUID source, UUID target) {
            return source.compareTo(target) <= 0 ? new UnorderedAssetPair(source, target) : new UnorderedAssetPair(target, source);
        }
    }

    public void deleteCustomRelationInstance(UUID assetId, UUID instanceId, String actor, String activeDept) {
        if (assetId == null || instanceId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "资产 ID 与关系实例 ID 不能为空");
        }
        requireAssetAccess(assetId, activeDept, true);
        CatalogAssetRelationInstance existing = relationInstanceRepo
            .findById(instanceId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "资产关系实例不存在"));
        if (!assetId.equals(existing.getSourceAssetId()) && !assetId.equals(existing.getTargetAssetId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "资产关系实例不存在");
        }
        UUID neighbor = assetId.equals(existing.getSourceAssetId()) ? existing.getTargetAssetId() : existing.getSourceAssetId();
        requireAssetAccess(neighbor, activeDept, true);
        relationInstanceRepo.delete(existing);
        audit(
            "CATALOG_METAMODEL_RELATION_INSTANCE_DELETE",
            instanceId.toString(),
            Map.of("summary", "删除资产自定义关系", "relationCode", existing.getRelationCode(), "actor", resolveActor(actor))
        );
    }

    private void requireAssetAccess(UUID assetId, String activeDept, boolean edit) {
        if (assetId == null || !assetPortal.canAccessMetamodelAsset(assetId, activeDept, edit)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "资产不存在或无权访问");
        }
    }

    @Transactional(readOnly = true)
    public ImpactGraphResult findImpactNeighbors(UUID assetId, int maxDepth, String direction, String activeDept) {
        requireAssetAccess(assetId, activeDept, false);
        int safeDepth = Math.max(1, Math.min(maxDepth, MAX_IMPACT_DEPTH));
        String dir = StringUtils.hasText(direction) ? direction.trim().toUpperCase(Locale.ROOT) : "BOTH";
        if (!"UPSTREAM".equals(dir) && !"DOWNSTREAM".equals(dir) && !"BOTH".equals(dir)) {
            dir = "BOTH";
        }
        boolean upstreamEnabled = "UPSTREAM".equals(dir) || "BOTH".equals(dir);
        boolean downstreamEnabled = "DOWNSTREAM".equals(dir) || "BOTH".equals(dir);

        Map<String, CatalogMetamodelRelation> relationByCode = loadRelationMap();

        Set<UUID> visited = new LinkedHashSet<>();
        visited.add(assetId);
        Map<UUID, Boolean> visible = new HashMap<>();
        visible.put(assetId, true);
        Set<UUID> seenEdges = new LinkedHashSet<>();
        List<ImpactNode> nodes = new ArrayList<>();
        List<ImpactEdge> edges = new ArrayList<>();

        Deque<UUID> frontier = new ArrayDeque<>();
        frontier.add(assetId);

        for (int hop = 1; hop <= safeDepth && !frontier.isEmpty(); hop++) {
            Deque<UUID> nextFrontier = new ArrayDeque<>();
            while (!frontier.isEmpty()) {
                UUID current = frontier.poll();
                List<CatalogAssetRelationInstance> direct = relationInstanceRepo.findBySourceAssetIdOrTargetAssetIdOrderByCreatedAtDesc(
                    current,
                    current
                );
                for (CatalogAssetRelationInstance inst : direct) {
                    if (inst == null || inst.getSourceAssetId() == null || inst.getTargetAssetId() == null) {
                        continue;
                    }
                    CatalogMetamodelRelation rel = relationByCode.get(inst.getRelationCode());
                    if (rel != null && !rel.isEnabled()) {
                        continue;
                    }
                    boolean directional = rel == null || rel.isDirectional();
                    UUID neighbor = null;
                    String neighborType = null;
                    String traverseDir = null;

                    if (current.equals(inst.getSourceAssetId())) {
                        if (downstreamEnabled || !directional) {
                            neighbor = inst.getTargetAssetId();
                            neighborType = inst.getTargetTypeCode() != null
                                ? inst.getTargetTypeCode()
                                : (rel != null ? rel.getTargetTypeCode() : null);
                            traverseDir = directional ? "DOWNSTREAM" : "UNDIRECTED";
                        }
                    } else if (current.equals(inst.getTargetAssetId())) {
                        if (upstreamEnabled || !directional) {
                            neighbor = inst.getSourceAssetId();
                            neighborType = inst.getSourceTypeCode() != null
                                ? inst.getSourceTypeCode()
                                : (rel != null ? rel.getSourceTypeCode() : null);
                            traverseDir = directional ? "UPSTREAM" : "UNDIRECTED";
                        }
                    }

                    if (neighbor == null || !visible.computeIfAbsent(neighbor, id -> assetPortal.canAccessMetamodelAsset(id, activeDept, false))) {
                        continue;
                    }

                    if (inst.getId() == null || seenEdges.add(inst.getId())) {
                        edges.add(
                            new ImpactEdge(
                                inst.getId(),
                                inst.getRelationCode(),
                                rel != null ? rel.getName() : inst.getRelationCode(),
                                inst.getSourceAssetId(),
                                inst.getTargetAssetId(),
                                inst.getSourceTypeCode(),
                                inst.getTargetTypeCode(),
                                directional,
                                inst.getPropertiesJson(),
                                hop
                            )
                        );
                    }

                    if (visited.add(neighbor)) {
                        nodes.add(new ImpactNode(neighbor, neighborType, hop, traverseDir));
                        nextFrontier.add(neighbor);
                    }
                }
            }
            frontier = nextFrontier;
        }

        return new ImpactGraphResult(assetId, safeDepth, dir, List.copyOf(nodes), List.copyOf(edges));
    }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    private void ensureParentValidAndAcyclic(String selfCode, String parentCode) {
        if (selfCode.equals(parentCode)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "元模型父类型不能指向自身: " + selfCode);
        }
        CatalogMetamodelType parent = typeRepo
            .findByCode(parentCode)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "父元模型类型不存在: " + parentCode));

        Set<String> visited = new HashSet<>();
        visited.add(selfCode);
        String cursor = parent.getCode();
        while (cursor != null) {
            if (!visited.add(cursor)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "元模型类型继承关系存在循环: " + cursor);
            }
            CatalogMetamodelType ancestor = typeRepo.findByCode(cursor).orElse(null);
            cursor = ancestor != null ? normalizeOptionalCode(ancestor.getParentTypeCode()) : null;
        }
    }

    private boolean isTypeCompatible(String actualTypeCode, String expectedTypeCode) {
        if (actualTypeCode.equals(expectedTypeCode)) {
            return true;
        }
        Set<String> visited = new HashSet<>();
        String cursor = actualTypeCode;
        while (cursor != null && visited.add(cursor)) {
            if (cursor.equals(expectedTypeCode)) {
                return true;
            }
            CatalogMetamodelType type = typeRepo.findByCode(cursor).orElse(null);
            cursor = type != null ? normalizeOptionalCode(type.getParentTypeCode()) : null;
        }
        return false;
    }

    private Map<String, CatalogMetamodelAttribute> resolveActiveAttributesByKey(CatalogMetamodelType type) {
        List<String> chain = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        String cursor = type.getCode();
        while (cursor != null && visited.add(cursor)) {
            chain.add(cursor);
            CatalogMetamodelType current = cursor.equals(type.getCode()) ? type : typeRepo.findByCode(cursor).orElse(null);
            cursor = current != null ? normalizeOptionalCode(current.getParentTypeCode()) : null;
        }

        // Apply ancestors from root -> child so child definitions override inherited ones with same key
        Map<String, CatalogMetamodelAttribute> byKey = new LinkedHashMap<>();
        for (int i = chain.size() - 1; i >= 0; i--) {
            String code = chain.get(i);
            List<CatalogMetamodelAttribute> defs = attributeRepo.findByTypeCodeAndEnabledTrueOrderBySortOrderAscAttrKeyAsc(code);
            if (defs != null) {
                for (CatalogMetamodelAttribute def : defs) {
                    byKey.put(def.getAttrKey(), def);
                }
            }
        }
        return byKey;
    }

    private Object validateTypedValue(
        String attrKey,
        String attrName,
        String valueType,
        List<String> enumOptions,
        Object raw
    ) {
        String label = attrKey + "（" + attrName + "）";
        if (raw instanceof Map<?, ?> || raw instanceof Collection<?>) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "属性 " + label + " 不支持嵌套对象或数组值");
        }
        return switch (valueType) {
            case "STRING" -> String.valueOf(raw);
            case "REF" -> {
                String text = String.valueOf(raw).trim();
                if (text.isEmpty()) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "引用属性 " + label + " 不能为空");
                }
                yield text;
            }
            case "NUMBER" -> parseNumberValue(label, raw);
            case "BOOLEAN" -> parseBooleanValue(label, raw);
            case "DATE" -> parseDateValue(label, raw);
            case "ENUM" -> parseEnumValue(label, enumOptions, raw);
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的属性值类型: " + valueType);
        };
    }

    private BigDecimal parseNumberValue(String label, Object raw) {
        if (raw instanceof Boolean) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "数值属性 " + label + " 不能为布尔值");
        }
        if (raw instanceof BigDecimal bd) {
            return bd;
        }
        if (raw instanceof Double d && (!Double.isFinite(d))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "数值属性 " + label + " 必须为有效数字");
        }
        if (raw instanceof Float f && (!Float.isFinite(f))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "数值属性 " + label + " 必须为有效数字");
        }
        try {
            return new BigDecimal(String.valueOf(raw).trim());
        } catch (NumberFormatException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "数值属性 " + label + " 格式无效: " + raw);
        }
    }

    private Boolean parseBooleanValue(String label, Object raw) {
        if (raw instanceof Boolean b) {
            return b;
        }
        if (raw instanceof String s) {
            String trimmed = s.trim();
            if ("true".equalsIgnoreCase(trimmed)) {
                return Boolean.TRUE;
            }
            if ("false".equalsIgnoreCase(trimmed)) {
                return Boolean.FALSE;
            }
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "布尔属性 " + label + " 仅允许 true 或 false: " + raw);
    }

    private String parseDateValue(String label, Object raw) {
        String text = String.valueOf(raw).trim();
        if (isValidIsoDateOrTimestamp(text)) {
            return text;
        }
        throw new ResponseStatusException(
            HttpStatus.BAD_REQUEST,
            "日期属性 " + label + " 必须为 ISO-8601 日期格式（如 2026-12-02）: " + raw
        );
    }

    private boolean isValidIsoDateOrTimestamp(String text) {
        try {
            LocalDate.parse(text);
            return true;
        } catch (DateTimeParseException ignored) {
            // Try timestamp formats below
        }
        try {
            Instant.parse(text);
            return true;
        } catch (DateTimeParseException ignored) {
            // Try OffsetDateTime below
        }
        try {
            OffsetDateTime.parse(text);
            return true;
        } catch (DateTimeParseException ignored) {
            // Try LocalDateTime below
        }
        try {
            LocalDateTime.parse(text);
            return true;
        } catch (DateTimeParseException ignored) {
            return false;
        }
    }

    private String parseEnumValue(String label, List<String> enumOptions, Object raw) {
        String text = String.valueOf(raw).trim();
        if (enumOptions == null || enumOptions.isEmpty() || !enumOptions.contains(text)) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "枚举属性 " + label + " 取值不在允许范围内: " + text
            );
        }
        return text;
    }

    private List<String> validateAndParseEnumOptions(String valueType, String rawJson) {
        if (!"ENUM".equals(valueType)) {
            return null;
        }
        if (!StringUtils.hasText(rawJson)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ENUM 类型属性必须提供非空 enumOptionsJson 选项数组");
        }
        try {
            List<String> parsed = objectMapper.readValue(rawJson, new TypeReference<List<String>>() {});
            Set<String> deduped = new LinkedHashSet<>();
            if (parsed != null) {
                for (String item : parsed) {
                    String trimmed = trimToNull(item);
                    if (trimmed != null) {
                        deduped.add(trimmed);
                    }
                }
            }
            if (deduped.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ENUM 枚举选项列表不能为空");
            }
            return new ArrayList<>(deduped);
        } catch (JsonProcessingException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "enumOptionsJson 必须为合法 JSON 字符串数组");
        }
    }

    private List<String> parseEnumOptionsOrEmpty(String rawJson) {
        if (!StringUtils.hasText(rawJson)) {
            return List.of();
        }
        try {
            List<String> parsed = objectMapper.readValue(rawJson, new TypeReference<List<String>>() {});
            return parsed == null ? List.of() : parsed.stream().filter(Objects::nonNull).map(String::trim).filter(s -> !s.isEmpty()).toList();
        } catch (JsonProcessingException ex) {
            return List.of();
        }
    }

    private Map<String, CatalogMetamodelRelation> loadRelationMap() {
        Map<String, CatalogMetamodelRelation> map = new HashMap<>();
        List<CatalogMetamodelRelation> all = relationRepo.findAllByOrderByCodeAsc();
        if (all != null) {
            for (CatalogMetamodelRelation rel : all) {
                map.put(rel.getCode(), rel);
            }
        }
        return map;
    }

    private CustomRelationView toRelationView(CatalogAssetRelationInstance inst, CatalogMetamodelRelation rel, UUID perspectiveAssetId) {
        boolean directional = rel == null || rel.isDirectional();
        String relDirection;
        if (!directional) {
            relDirection = "BIDIRECTIONAL";
        } else if (perspectiveAssetId.equals(inst.getSourceAssetId())) {
            relDirection = "OUTGOING";
        } else {
            relDirection = "INCOMING";
        }
        return new CustomRelationView(
            inst.getId(),
            inst.getRelationCode(),
            rel != null ? rel.getName() : inst.getRelationCode(),
            inst.getSourceAssetId(),
            inst.getTargetAssetId(),
            inst.getSourceTypeCode(),
            inst.getTargetTypeCode(),
            rel != null ? rel.getCardinality() : "MANY_TO_MANY",
            directional,
            relDirection,
            inst.getPropertiesJson(),
            inst.getCreatedBy(),
            inst.getCreatedAt()
        );
    }

    private String requireExistingTypeCode(String raw, String fieldLabel) {
        String code = requireValidCode(raw, fieldLabel);
        if (!typeRepo.existsByCode(code)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, fieldLabel + "不存在: " + code);
        }
        return code;
    }

    private String requireValidCode(String raw, String fieldLabel) {
        String trimmed = trimToNull(raw);
        if (trimmed == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, fieldLabel + "不能为空");
        }
        String upper = trimmed.toUpperCase(Locale.ROOT);
        if (!CODE_PATTERN.matcher(upper).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, fieldLabel + "仅允许大写字母开头，包含字母、数字、下划线或短横线");
        }
        return upper;
    }

    private String requireValidAttrKey(String raw) {
        String trimmed = trimToNull(raw);
        if (trimmed == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "属性键不能为空");
        }
        if (!ATTR_KEY_PATTERN.matcher(trimmed).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "属性键仅允许字母开头，包含字母、数字、下划线、短横线或点号");
        }
        return trimmed;
    }

    private String requireNonBlank(String raw, String fieldLabel, int maxLen) {
        String trimmed = trimToNull(raw);
        if (trimmed == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, fieldLabel + "不能为空");
        }
        if (trimmed.length() > maxLen) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, fieldLabel + "长度不能超过 " + maxLen);
        }
        return trimmed;
    }

    private String requireCategory(String raw) {
        String upper = normalizeUpper(raw);
        if (upper == null || !VALID_CATEGORIES.contains(upper)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "元模型分类必须为 TECHNICAL、BUSINESS 或 OPERATIONAL");
        }
        return upper;
    }

    private String requireValueType(String raw) {
        String upper = normalizeUpper(raw);
        if (upper == null || !VALID_VALUE_TYPES.contains(upper)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "属性值类型必须为 STRING、NUMBER、BOOLEAN、DATE、ENUM 或 REF");
        }
        return upper;
    }

    private String requireCardinality(String raw) {
        String upper = normalizeUpper(raw);
        if (upper == null) {
            return "MANY_TO_MANY";
        }
        if (!VALID_CARDINALITIES.contains(upper)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "关系基数必须为 ONE_TO_ONE、ONE_TO_MANY、MANY_TO_ONE 或 MANY_TO_MANY");
        }
        return upper;
    }

    private boolean isEmptyAttributeValue(Object raw) {
        if (raw == null) {
            return true;
        }
        if (raw instanceof String s) {
            return s.trim().isEmpty();
        }
        return false;
    }

    private void validateJsonSyntax(String rawJson, String message) {
        try {
            objectMapper.readTree(rawJson);
        } catch (JsonProcessingException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "元模型属性值序列化失败");
        }
    }

    private Object readJsonScalar(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (JsonProcessingException ex) {
            return json;
        }
    }

    private String normalizeOptionalCode(String raw) {
        String trimmed = trimToNull(raw);
        return trimmed == null ? null : trimmed.toUpperCase(Locale.ROOT);
    }

    private String normalizeUpper(String raw) {
        String trimmed = trimToNull(raw);
        return trimmed == null ? null : trimmed.toUpperCase(Locale.ROOT);
    }

    private String trimToNull(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String resolveActor(String actor) {
        String trimmed = trimToNull(actor);
        return trimmed != null ? trimmed : "system";
    }

    private void audit(String action, String resourceId, Map<String, Object> payload) {
        if (auditService != null) {
            auditService.auditAction(action, AuditStage.SUCCESS, resourceId, payload);
        }
    }
}
