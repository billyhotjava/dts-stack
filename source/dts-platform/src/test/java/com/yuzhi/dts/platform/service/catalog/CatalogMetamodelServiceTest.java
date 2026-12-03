package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogAssetCustomAttrValue;
import com.yuzhi.dts.platform.domain.catalog.CatalogAssetRelationInstance;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogMetadataStaging;
import com.yuzhi.dts.platform.domain.catalog.CatalogMetamodelAttribute;
import com.yuzhi.dts.platform.domain.catalog.CatalogMetamodelRelation;
import com.yuzhi.dts.platform.domain.catalog.CatalogMetamodelType;
import com.yuzhi.dts.platform.repository.catalog.CatalogAssetCustomAttrValueRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogAssetRelationInstanceRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMetadataStagingRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMetamodelAttributeRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMetamodelRelationRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMetamodelTypeRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class CatalogMetamodelServiceTest {

    private CatalogMetamodelTypeRepository typeRepo;
    private CatalogMetamodelAttributeRepository attributeRepo;
    private CatalogMetamodelRelationRepository relationRepo;
    private CatalogAssetCustomAttrValueRepository attrValueRepo;
    private CatalogAssetRelationInstanceRepository relationInstanceRepo;
    private AuditService auditService;
    private ObjectMapper objectMapper;
    private CatalogAssetPortalService assetPortal;
    private CatalogMetamodelService service;

    @BeforeEach
    void setUp() {
        typeRepo = mock(CatalogMetamodelTypeRepository.class);
        attributeRepo = mock(CatalogMetamodelAttributeRepository.class);
        relationRepo = mock(CatalogMetamodelRelationRepository.class);
        attrValueRepo = mock(CatalogAssetCustomAttrValueRepository.class);
        relationInstanceRepo = mock(CatalogAssetRelationInstanceRepository.class);
        auditService = mock(AuditService.class);
        objectMapper = new ObjectMapper();
        assetPortal = mock(CatalogAssetPortalService.class);
        when(assetPortal.canAccessMetamodelAsset(any(), anyString(), anyBoolean())).thenReturn(true);
        service = new CatalogMetamodelService(
            typeRepo,
            attributeRepo,
            relationRepo,
            attrValueRepo,
            relationInstanceRepo,
            objectMapper,
            auditService,
            assetPortal
        );

        when(typeRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(attributeRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(relationRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(attrValueRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(relationInstanceRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    // -------------------------------------------------------------------------
    // Type CRUD Tests
    // -------------------------------------------------------------------------

    @Test
    void createCustomTypeSucceedsAndPreventsDuplicateCode() {
        CatalogMetamodelType tableType = type("TABLE", "TECHNICAL", null, true);
        when(typeRepo.existsByCode("CUSTOM_VIEW")).thenReturn(false);
        when(typeRepo.findByCode("TABLE")).thenReturn(Optional.of(tableType));

        CatalogMetamodelType created = service.createType(
            new CatalogMetamodelService.TypeRequest("custom_view", "自定义视图", "technical", "table", "派生视图", true),
            "alice"
        );

        assertThat(created.getId()).isNotNull();
        assertThat(created.getCode()).isEqualTo("CUSTOM_VIEW");
        assertThat(created.getCategory()).isEqualTo("TECHNICAL");
        assertThat(created.getParentTypeCode()).isEqualTo("TABLE");
        assertThat(created.isBuiltin()).isFalse();
        assertThat(created.isEnabled()).isTrue();

        when(typeRepo.existsByCode("CUSTOM_VIEW")).thenReturn(true);
        assertThatThrownBy(() ->
            service.createType(
                new CatalogMetamodelService.TypeRequest("CUSTOM_VIEW", "重复视图", "TECHNICAL", null, null, true),
                "alice"
            )
        )
            .isInstanceOf(ResponseStatusException.class)
            .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
            .isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void preventsDirectAndMultiHopParentCyclesOnTypeUpdate() {
        CatalogMetamodelType typeA = type("TYPE_A", "BUSINESS", null, false);
        CatalogMetamodelType typeB = type("TYPE_B", "BUSINESS", "TYPE_A", false);
        CatalogMetamodelType typeC = type("TYPE_C", "BUSINESS", "TYPE_B", false);

        when(typeRepo.findById(typeA.getId())).thenReturn(Optional.of(typeA));
        when(typeRepo.findByCode("TYPE_A")).thenReturn(Optional.of(typeA));
        when(typeRepo.findByCode("TYPE_B")).thenReturn(Optional.of(typeB));
        when(typeRepo.findByCode("TYPE_C")).thenReturn(Optional.of(typeC));

        // Direct self cycle: A -> A
        assertThatThrownBy(() ->
            service.updateType(
                typeA.getId(),
                new CatalogMetamodelService.TypeRequest(null, "A", "BUSINESS", "TYPE_A", null, true),
                "alice"
            )
        )
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("不能指向自身");

        // Multi-hop cycle: A -> C -> B -> A
        assertThatThrownBy(() ->
            service.updateType(
                typeA.getId(),
                new CatalogMetamodelService.TypeRequest(null, "A", "BUSINESS", "TYPE_C", null, true),
                "alice"
            )
        )
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("循环");
    }

    @Test
    void blocksDeletingBuiltinTypeAndReferencedCustomType() {
        CatalogMetamodelType builtin = type("TABLE", "TECHNICAL", "SCHEMA", true);
        when(typeRepo.findById(builtin.getId())).thenReturn(Optional.of(builtin));

        assertThatThrownBy(() -> service.deleteType(builtin.getId(), "alice"))
            .isInstanceOf(ResponseStatusException.class)
            .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
            .isEqualTo(HttpStatus.BAD_REQUEST);
        verify(typeRepo, never()).delete(builtin);

        CatalogMetamodelType custom = type("DATASET_TOPIC", "BUSINESS", null, false);
        when(typeRepo.findById(custom.getId())).thenReturn(Optional.of(custom));
        when(attributeRepo.existsByTypeCode("DATASET_TOPIC")).thenReturn(true);

        assertThatThrownBy(() -> service.deleteType(custom.getId(), "alice"))
            .isInstanceOf(ResponseStatusException.class)
            .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
            .isEqualTo(HttpStatus.CONFLICT);

        when(attributeRepo.existsByTypeCode("DATASET_TOPIC")).thenReturn(false);
        when(typeRepo.existsByParentTypeCode("DATASET_TOPIC")).thenReturn(false);
        when(relationRepo.existsBySourceTypeCodeOrTargetTypeCode("DATASET_TOPIC", "DATASET_TOPIC")).thenReturn(false);

        service.deleteType(custom.getId(), "alice");
        verify(typeRepo).delete(custom);
    }

    // -------------------------------------------------------------------------
    // Attribute CRUD & Value Validation Tests
    // -------------------------------------------------------------------------

    @Test
    void attributeCrudValidatesTypeExistenceValueTypeAndEnumOptions() {
        when(typeRepo.existsByCode("TABLE")).thenReturn(true);
        when(typeRepo.existsByCode("UNKNOWN")).thenReturn(false);

        assertThatThrownBy(() ->
            service.createAttribute(
                new CatalogMetamodelService.AttributeRequest("UNKNOWN", "sla", "SLA", "STRING", false, null, null, null, 0, true),
                "alice"
            )
        )
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("不存在");

        assertThatThrownBy(() ->
            service.createAttribute(
                new CatalogMetamodelService.AttributeRequest("TABLE", "tier", "分层", "ENUM", true, "[]", null, null, 0, true),
                "alice"
            )
        )
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("枚举选项");

        CatalogMetamodelAttribute enumAttr = service.createAttribute(
            new CatalogMetamodelService.AttributeRequest(
                "TABLE",
                "slaTier",
                "SLA 等级",
                "ENUM",
                true,
                "[\"P0\",\"P1\",\"P2\"]",
                "P1",
                "服务保障等级",
                10,
                true
            ),
            "alice"
        );
        assertThat(enumAttr.getValueType()).isEqualTo("ENUM");
        assertThat(enumAttr.getEnumOptionsJson()).isEqualTo("[\"P0\",\"P1\",\"P2\"]");
        assertThat(enumAttr.getDefaultValue()).isEqualTo("P1");
    }

    @Test
    void validatesAllAttributeValueTypesRequiredChecksAndRejectsUnknownKeys() {
        CatalogMetamodelType tableType = type("TABLE", "TECHNICAL", null, true);
        when(typeRepo.findByCode("TABLE")).thenReturn(Optional.of(tableType));

        CatalogMetamodelAttribute aString = attr("TABLE", "bizOwner", "业务负责人", "STRING", true, null);
        CatalogMetamodelAttribute aNumber = attr("TABLE", "retentionDays", "保留天数", "NUMBER", true, null);
        CatalogMetamodelAttribute aBool = attr("TABLE", "isCore", "核心表", "BOOLEAN", false, null);
        CatalogMetamodelAttribute aDate = attr("TABLE", "effectiveDate", "生效日期", "DATE", false, null);
        CatalogMetamodelAttribute aEnum = attr("TABLE", "slaTier", "SLA等级", "ENUM", true, "[\"P0\",\"P1\",\"P2\"]");
        CatalogMetamodelAttribute aRef = attr("TABLE", "sourceSystemRef", "源系统引用", "REF", false, null);

        when(attributeRepo.findByTypeCodeAndEnabledTrueOrderBySortOrderAscAttrKeyAsc("TABLE"))
            .thenReturn(List.of(aString, aNumber, aBool, aDate, aEnum, aRef));

        // 1. Valid payload across all 6 value types
        Map<String, Object> validInput = new LinkedHashMap<>();
        validInput.put("bizOwner", "张工");
        validInput.put("retentionDays", "90");
        validInput.put("isCore", "true");
        validInput.put("effectiveDate", "2026-12-02");
        validInput.put("slaTier", "P0");
        validInput.put("sourceSystemRef", "ERP-CORE-01");

        Map<String, Object> validated = service.validateCustomAttributes("TABLE", validInput);
        assertThat(validated.get("bizOwner")).isEqualTo("张工");
        assertThat(validated.get("retentionDays")).isEqualTo(new BigDecimal("90"));
        assertThat(validated.get("isCore")).isEqualTo(Boolean.TRUE);
        assertThat(validated.get("effectiveDate")).isEqualTo("2026-12-02");
        assertThat(validated.get("slaTier")).isEqualTo("P0");
        assertThat(validated.get("sourceSystemRef")).isEqualTo("ERP-CORE-01");

        // 2. Missing required attribute rejected
        assertThatThrownBy(() ->
            service.validateCustomAttributes("TABLE", Map.of("bizOwner", "张工", "slaTier", "P0"))
        )
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("retentionDays");

        // 3. Unknown attr_key rejected
        Map<String, Object> unknownKeyInput = new LinkedHashMap<>(validInput);
        unknownKeyInput.put("nonExistentKey", "x");
        assertThatThrownBy(() -> service.validateCustomAttributes("TABLE", unknownKeyInput))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("nonExistentKey");

        // 4. Invalid NUMBER rejected
        Map<String, Object> badNum = new LinkedHashMap<>(validInput);
        badNum.put("retentionDays", "ninety");
        assertThatThrownBy(() -> service.validateCustomAttributes("TABLE", badNum))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("retentionDays");

        // 5. Invalid BOOLEAN rejected
        Map<String, Object> badBool = new LinkedHashMap<>(validInput);
        badBool.put("isCore", "yes");
        assertThatThrownBy(() -> service.validateCustomAttributes("TABLE", badBool))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("isCore");

        // 6. Invalid DATE rejected
        Map<String, Object> badDate = new LinkedHashMap<>(validInput);
        badDate.put("effectiveDate", "2026-13-45");
        assertThatThrownBy(() -> service.validateCustomAttributes("TABLE", badDate))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("effectiveDate");

        // 7. Invalid ENUM rejected
        Map<String, Object> badEnum = new LinkedHashMap<>(validInput);
        badEnum.put("slaTier", "P9");
        assertThatThrownBy(() -> service.validateCustomAttributes("TABLE", badEnum))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("slaTier");
    }

    @Test
    void saveAssetCustomAttributesUpsertsAndDeletesClearedOptionalValues() {
        UUID assetId = UUID.randomUUID();
        CatalogMetamodelType tableType = type("TABLE", "TECHNICAL", null, true);
        when(typeRepo.findByCode("TABLE")).thenReturn(Optional.of(tableType));
        CatalogMetamodelAttribute reqAttr = attr("TABLE", "slaTier", "SLA等级", "ENUM", true, "[\"P0\",\"P1\"]");
        CatalogMetamodelAttribute optAttr = attr("TABLE", "remark", "备注", "STRING", false, null);
        when(attributeRepo.findByTypeCodeAndEnabledTrueOrderBySortOrderAscAttrKeyAsc("TABLE"))
            .thenReturn(List.of(reqAttr, optAttr));

        CatalogAssetCustomAttrValue existingStale = new CatalogAssetCustomAttrValue();
        existingStale.setId(UUID.randomUUID());
        existingStale.setAssetId(assetId);
        existingStale.setTypeCode("TABLE");
        existingStale.setAttrKey("remark");
        existingStale.setValueJson("\"old\"");

        when(attrValueRepo.findByAssetIdAndTypeCodeOrderByAttrKeyAsc(assetId, "TABLE"))
            .thenReturn(List.of(existingStale));

        service.saveAssetCustomAttributes(assetId, "TABLE", Map.of("slaTier", "P0"), "alice", "D01");

        verify(attrValueRepo).save(any(CatalogAssetCustomAttrValue.class));
        verify(attrValueRepo).delete(existingStale);
    }

    // -------------------------------------------------------------------------
    // Relation CRUD, Instances & Multi-Hop Impact Analysis Tests
    // -------------------------------------------------------------------------

    @Test
    void relationCrudValidatesEndpointTypesAndBlocksDeletingReferencedRelation() {
        when(typeRepo.existsByCode("TABLE")).thenReturn(true);
        when(typeRepo.existsByCode("REPORT")).thenReturn(true);
        when(typeRepo.existsByCode("MISSING")).thenReturn(false);

        assertThatThrownBy(() ->
            service.createRelation(
                new CatalogMetamodelService.RelationRequest("BAD_REL", "非法关系", "TABLE", "MISSING", "ONE_TO_MANY", true, null, true),
                "alice"
            )
        )
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("不存在");

        CatalogMetamodelRelation rel = service.createRelation(
            new CatalogMetamodelService.RelationRequest("FEEDS_REPORT", "供给报表", "TABLE", "REPORT", "MANY_TO_MANY", true, "表驱动报表", true),
            "alice"
        );
        assertThat(rel.getCode()).isEqualTo("FEEDS_REPORT");
        assertThat(rel.getSourceTypeCode()).isEqualTo("TABLE");
        assertThat(rel.getTargetTypeCode()).isEqualTo("REPORT");

        when(relationRepo.findForUpdateById(rel.getId())).thenReturn(Optional.of(rel));
        when(relationInstanceRepo.existsByRelationCode("FEEDS_REPORT")).thenReturn(true);
        assertThatThrownBy(() -> service.deleteRelation(rel.getId(), "alice"))
            .isInstanceOf(ResponseStatusException.class)
            .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
            .isEqualTo(HttpStatus.CONFLICT);
    }

    @ParameterizedTest
    @CsvSource({
        "ONE_TO_ONE, true, false, false",
        "ONE_TO_ONE, false, true, false",
        "ONE_TO_MANY, true, false, true",
        "ONE_TO_MANY, false, true, false",
        "MANY_TO_ONE, true, false, false",
        "MANY_TO_ONE, false, true, true",
        "MANY_TO_MANY, true, true, true"
    })
    void createRelationInstanceHonorsConfiguredCardinality(
        String cardinality, boolean sourceOccupied, boolean targetOccupied, boolean allowed
    ) {
        UUID source = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        CatalogMetamodelRelation relation = relation("FEEDS_REPORT", "供给报表", "TABLE", "REPORT", true, true);
        relation.setCardinality(cardinality);
        when(relationRepo.findForUpdateByCode(relation.getCode())).thenReturn(Optional.of(relation));
        when(relationInstanceRepo.existsByRelationCodeAndSourceAssetId(relation.getCode(), source)).thenReturn(sourceOccupied);
        when(relationInstanceRepo.existsByRelationCodeAndTargetAssetId(relation.getCode(), target)).thenReturn(targetOccupied);
        var request = new CatalogMetamodelService.RelationInstanceRequest(relation.getCode(), source, target, null, null, null);

        if (allowed) {
            var created = service.createCustomRelationInstance(source, request, "alice", "D01");
            assertThat(created.targetAssetId()).isEqualTo(target);
        } else {
            assertThatThrownBy(() -> service.createCustomRelationInstance(source, request, "alice", "D01"))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
            verify(relationInstanceRepo, never()).save(any());
        }
    }

    @Test
    void undirectedOneToOneAlsoChecksEndpointsUsedInTheOppositeRole() {
        UUID current = UUID.randomUUID();
        UUID next = UUID.randomUUID();
        CatalogMetamodelRelation relation = relation("PEER", "同类资产", "TABLE", "TABLE", false, true);
        relation.setCardinality("ONE_TO_ONE");
        when(relationRepo.findForUpdateByCode(relation.getCode())).thenReturn(Optional.of(relation));
        when(relationInstanceRepo.existsByRelationCodeAndTargetAssetId(relation.getCode(), current)).thenReturn(true);
        var request = new CatalogMetamodelService.RelationInstanceRequest(relation.getCode(), current, next, null, null, null);

        assertThatThrownBy(() -> service.createCustomRelationInstance(current, request, "alice", "D01"))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        verify(relationInstanceRepo, never()).save(any());
    }

    @Test
    void relationDefinitionCanOnlyChangeToACardinalityThatFitsExistingLinks() {
        UUID source = UUID.randomUUID();
        CatalogMetamodelRelation relation = relation("FEEDS_REPORT", "供给报表", "TABLE", "REPORT", true, true);
        when(relationRepo.findForUpdateById(relation.getId())).thenReturn(Optional.of(relation));
        var first = endpoints(source, UUID.randomUUID());
        var second = endpoints(source, UUID.randomUUID());
        when(relationInstanceRepo.findEndpointsByRelationCode(relation.getCode()))
            .thenReturn(List.of(first, second));

        var oneToOne = new CatalogMetamodelService.RelationRequest(null, null, null, null, "ONE_TO_ONE", null, null, null);
        assertThatThrownBy(() -> service.updateRelation(relation.getId(), oneToOne, "alice"))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(relation.getCardinality()).isEqualTo("MANY_TO_MANY");
        verify(relationRepo, never()).save(any());

        var oneToMany = new CatalogMetamodelService.RelationRequest(null, null, null, null, "ONE_TO_MANY", null, null, null);
        assertThat(service.updateRelation(relation.getId(), oneToMany, "alice").getCardinality()).isEqualTo("ONE_TO_MANY");
    }

    private static CatalogAssetRelationInstanceRepository.RelationEndpoints endpoints(UUID source, UUID target) {
        var endpoints = mock(CatalogAssetRelationInstanceRepository.RelationEndpoints.class);
        when(endpoints.getSourceAssetId()).thenReturn(source);
        when(endpoints.getTargetAssetId()).thenReturn(target);
        return endpoints;
    }

    @Test
    void customRelationInstanceAndMultiHopImpactTraversalHandlesDirectionDepthCyclesAndDisabledRelations() {
        UUID assetX = UUID.randomUUID();
        UUID assetA = UUID.randomUUID();
        UUID assetB = UUID.randomUUID();
        UUID assetC = UUID.randomUUID();
        UUID assetD = UUID.randomUUID();
        UUID assetZ = UUID.randomUUID();

        CatalogMetamodelRelation relFeeds = relation("FEEDS_REPORT", "供给报表", "TABLE", "REPORT", true, true);
        CatalogMetamodelRelation relServes = relation("SERVES_API", "支撑接口", "REPORT", "API", true, true);
        CatalogMetamodelRelation relDisabled = relation("LEGACY_LINK", "已停用关系", "REPORT", "INDICATOR", true, false);
        CatalogMetamodelRelation relPeer = relation("PEER_SYNC", "对等同步", "TABLE", "TABLE", false, true);

        when(relationRepo.findForUpdateByCode("FEEDS_REPORT")).thenReturn(Optional.of(relFeeds));
        when(relationRepo.findForUpdateByCode("LEGACY_LINK")).thenReturn(Optional.of(relDisabled));
        when(relationRepo.findAllByOrderByCodeAsc()).thenReturn(List.of(relFeeds, relServes, relDisabled, relPeer));

        // Disabled relation cannot create instance
        assertThatThrownBy(() ->
            service.createCustomRelationInstance(
                assetA,
                new CatalogMetamodelService.RelationInstanceRequest("LEGACY_LINK", assetA, assetZ, null, null, null),
                "alice",
                "D01"
            )
        )
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("已停用");

        // Create valid instance
        when(relationInstanceRepo.findByRelationCodeAndSourceAssetIdAndTargetAssetId("FEEDS_REPORT", assetA, assetB))
            .thenReturn(Optional.empty());
        CatalogMetamodelService.CustomRelationView createdView = service.createCustomRelationInstance(
            assetA,
            new CatalogMetamodelService.RelationInstanceRequest("FEEDS_REPORT", assetA, assetB, null, null, "{\"weight\":1}"),
            "alice",
            "D01"
        );
        assertThat(createdView.relationCode()).isEqualTo("FEEDS_REPORT");
        assertThat(createdView.directionRelativeToAsset()).isEqualTo("OUTGOING");

        // Graph:
        // X --(FEEDS_REPORT)--> A --(FEEDS_REPORT)--> B --(SERVES_API)--> C --(SERVES_API)--> D
        // Cycle: C --(FEEDS_REPORT)--> A
        // Disabled: B --(LEGACY_LINK)--> Z
        CatalogAssetRelationInstance eXA = relInst("FEEDS_REPORT", assetX, assetA, "TABLE", "TABLE");
        CatalogAssetRelationInstance eAB = relInst("FEEDS_REPORT", assetA, assetB, "TABLE", "REPORT");
        CatalogAssetRelationInstance eBC = relInst("SERVES_API", assetB, assetC, "REPORT", "API");
        CatalogAssetRelationInstance eCD = relInst("SERVES_API", assetC, assetD, "API", "API");
        CatalogAssetRelationInstance eCA = relInst("FEEDS_REPORT", assetC, assetA, "API", "TABLE");
        CatalogAssetRelationInstance eBZ = relInst("LEGACY_LINK", assetB, assetZ, "REPORT", "INDICATOR");

        when(relationInstanceRepo.findBySourceAssetIdOrTargetAssetIdOrderByCreatedAtDesc(assetA, assetA))
            .thenReturn(List.of(eXA, eAB, eCA));
        when(relationInstanceRepo.findBySourceAssetIdOrTargetAssetIdOrderByCreatedAtDesc(assetB, assetB))
            .thenReturn(List.of(eAB, eBC, eBZ));
        when(relationInstanceRepo.findBySourceAssetIdOrTargetAssetIdOrderByCreatedAtDesc(assetC, assetC))
            .thenReturn(List.of(eBC, eCD, eCA));
        when(relationInstanceRepo.findBySourceAssetIdOrTargetAssetIdOrderByCreatedAtDesc(assetX, assetX))
            .thenReturn(List.of(eXA));
        when(relationInstanceRepo.findBySourceAssetIdOrTargetAssetIdOrderByCreatedAtDesc(assetD, assetD))
            .thenReturn(List.of(eCD));

        // 1. Downstream depth=2 from A -> B (hop 1), C (hop 2); excludes D (hop 3), X (upstream), Z (disabled)
        CatalogMetamodelService.ImpactGraphResult downstream2 = service.findImpactNeighbors(assetA, 2, "DOWNSTREAM", "D01");
        assertThat(downstream2.nodes())
            .extracting(CatalogMetamodelService.ImpactNode::assetId)
            .containsExactly(assetB, assetC);
        assertThat(downstream2.nodes())
            .extracting(CatalogMetamodelService.ImpactNode::hop)
            .containsExactly(1, 2);
        assertThat(downstream2.edges())
            .extracting(CatalogMetamodelService.ImpactEdge::relationCode)
            .doesNotContain("LEGACY_LINK");

        // 2. Both directions depth=3 from A -> X (hop 1), B (hop 1), C (hop 1 via eCA or hop 2 via eBC), D
        CatalogMetamodelService.ImpactGraphResult both3 = service.findImpactNeighbors(assetA, 3, "BOTH", "D01");
        assertThat(both3.nodes())
            .extracting(CatalogMetamodelService.ImpactNode::assetId)
            .containsExactlyInAnyOrder(assetX, assetB, assetC, assetD)
            .doesNotContain(assetZ);

        // 3. Undirected relation traverses even under UPSTREAM-only query
        UUID peer1 = UUID.randomUUID();
        UUID peer2 = UUID.randomUUID();
        CatalogAssetRelationInstance ePeer = relInst("PEER_SYNC", peer1, peer2, "TABLE", "TABLE");
        when(relationInstanceRepo.findBySourceAssetIdOrTargetAssetIdOrderByCreatedAtDesc(peer1, peer1))
            .thenReturn(List.of(ePeer));
        CatalogMetamodelService.ImpactGraphResult undirectedUpstream = service.findImpactNeighbors(peer1, 1, "UPSTREAM", "D01");
        assertThat(undirectedUpstream.nodes())
            .extracting(CatalogMetamodelService.ImpactNode::assetId)
            .containsExactly(peer2);
        assertThat(undirectedUpstream.nodes().getFirst().relationDirection()).isEqualTo("UNDIRECTED");

        when(assetPortal.canAccessMetamodelAsset(assetB, "D01", false)).thenReturn(false);
        CatalogMetamodelService.ImpactGraphResult restricted = service.findImpactNeighbors(assetA, 2, "DOWNSTREAM", "D01");
        assertThat(restricted.nodes()).isEmpty();
        assertThat(restricted.edges()).isEmpty();
    }

    @Test
    void deniesDirectWritesWhenCurrentAssetIsReadOnly() {
        UUID assetId = UUID.randomUUID();
        when(assetPortal.canAccessMetamodelAsset(assetId, "D01", true)).thenReturn(false);

        assertThatThrownBy(() -> service.saveAssetCustomAttributes(assetId, "TABLE", Map.of("slaTier", "P0"), "alice", "D01"))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(attrValueRepo, never()).save(any());
    }

    // -------------------------------------------------------------------------
    // State-Pull Integration Hook Test (MetadataStagingApprovalService)
    // -------------------------------------------------------------------------

    @Test
    void stagingApprovalHookValidatesAndPersistsCustomAttributesOnApproval() {
        CatalogMetadataStagingRepository stagingRepo = mock(CatalogMetadataStagingRepository.class);
        CatalogDatasetRepository datasetRepo = mock(CatalogDatasetRepository.class);
        GovernanceProperties props = new GovernanceProperties();
        props.setRelaxed(false);
        MetadataStagingApprovalService stagingService = new MetadataStagingApprovalService(
            stagingRepo,
            datasetRepo,
            props,
            auditService,
            objectMapper
        );
        stagingService.setMetamodelService(service);
        when(stagingRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        CatalogMetamodelType tableType = type("TABLE", "TECHNICAL", null, true);
        when(typeRepo.findByCode("TABLE")).thenReturn(Optional.of(tableType));
        CatalogMetamodelAttribute slaAttr = attr("TABLE", "slaTier", "SLA等级", "ENUM", true, "[\"P0\",\"P1\"]");
        when(attributeRepo.findByTypeCodeAndEnabledTrueOrderBySortOrderAscAttrKeyAsc("TABLE"))
            .thenReturn(List.of(slaAttr));

        UUID datasetId = UUID.randomUUID();

        // Staging with invalid custom attribute value fails immediately
        assertThatThrownBy(() ->
            stagingService.stage(
                "CATALOG",
                datasetId.toString(),
                datasetId,
                "dwd_orders",
                "UPDATE",
                Map.of("summary", "update"),
                Map.of("metamodelTypeCode", "TABLE", "customAttributes", Map.of("slaTier", "INVALID")),
                "alice"
            )
        )
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("slaTier");

        // Staging with valid custom attribute succeeds and saves on peer approval
        CatalogMetadataStaging batch = stagingService.stage(
            "CATALOG",
            datasetId.toString(),
            datasetId,
            "dwd_orders",
            "UPDATE",
            Map.of("summary", "update"),
            Map.of("metamodelTypeCode", "TABLE", "customAttributes", Map.of("slaTier", "P0")),
            "alice"
        );
        CatalogDataset dataset = new CatalogDataset();
        dataset.setId(datasetId);
        dataset.setName("dwd_orders");
        when(stagingRepo.findForDecisionById(batch.getId())).thenReturn(Optional.of(batch));
        when(datasetRepo.findById(datasetId)).thenReturn(Optional.of(dataset));
        when(attrValueRepo.findByAssetIdAndTypeCodeOrderByAttrKeyAsc(datasetId, "TABLE")).thenReturn(List.of());

        stagingService.approve(batch.getId(), "approved", "bob");
        verify(attrValueRepo).save(any(CatalogAssetCustomAttrValue.class));
    }

    // -------------------------------------------------------------------------
    // Fixtures
    // -------------------------------------------------------------------------

    private static CatalogMetamodelType type(String code, String category, String parentCode, boolean builtin) {
        CatalogMetamodelType t = new CatalogMetamodelType();
        t.setId(UUID.randomUUID());
        t.setCode(code);
        t.setName(code);
        t.setCategory(category);
        t.setParentTypeCode(parentCode);
        t.setBuiltin(builtin);
        t.setEnabled(true);
        return t;
    }

    private static CatalogMetamodelAttribute attr(
        String typeCode,
        String key,
        String name,
        String valueType,
        boolean required,
        String enumJson
    ) {
        CatalogMetamodelAttribute a = new CatalogMetamodelAttribute();
        a.setId(UUID.randomUUID());
        a.setTypeCode(typeCode);
        a.setAttrKey(key);
        a.setAttrName(name);
        a.setValueType(valueType);
        a.setRequired(required);
        a.setEnumOptionsJson(enumJson);
        a.setEnabled(true);
        return a;
    }

    private static CatalogMetamodelRelation relation(
        String code,
        String name,
        String srcType,
        String tgtType,
        boolean directional,
        boolean enabled
    ) {
        CatalogMetamodelRelation r = new CatalogMetamodelRelation();
        r.setId(UUID.randomUUID());
        r.setCode(code);
        r.setName(name);
        r.setSourceTypeCode(srcType);
        r.setTargetTypeCode(tgtType);
        r.setCardinality("MANY_TO_MANY");
        r.setDirectional(directional);
        r.setEnabled(enabled);
        return r;
    }

    private static CatalogAssetRelationInstance relInst(
        String code,
        UUID src,
        UUID tgt,
        String srcType,
        String tgtType
    ) {
        CatalogAssetRelationInstance inst = new CatalogAssetRelationInstance();
        inst.setId(UUID.randomUUID());
        inst.setRelationCode(code);
        inst.setSourceAssetId(src);
        inst.setTargetAssetId(tgt);
        inst.setSourceTypeCode(srcType);
        inst.setTargetTypeCode(tgtType);
        return inst;
    }
}
