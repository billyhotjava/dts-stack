package com.yuzhi.dts.platform.service.governance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.governance.GovIndicatorDefinition;
import com.yuzhi.dts.platform.domain.governance.GovIndicatorVersion;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.governance.GovIndicatorDefinitionRepository;
import com.yuzhi.dts.platform.repository.governance.GovIndicatorReferenceRepository;
import com.yuzhi.dts.platform.repository.governance.GovIndicatorVersionRepository;
import com.yuzhi.dts.platform.repository.modeling.CatalogModelServingProjectionRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.policy.DataLevel;
import com.yuzhi.dts.platform.service.catalog.CatalogDomainDictionaryReadPort;
import com.yuzhi.dts.platform.service.catalog.CodeAssetGrantWriter;
import com.yuzhi.dts.platform.service.governance.dto.IndicatorDto;
import com.yuzhi.dts.platform.service.governance.dto.IndicatorDto.CustomAttribute;
import com.yuzhi.dts.platform.service.governance.request.IndicatorUpsertRequest;
import com.yuzhi.dts.platform.service.query.QueryGateway;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.OrganizationVisibilityService;
import com.yuzhi.dts.platform.service.security.SecuritySqlRewriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class IndicatorCustomAttributesTest {

    private static final Instant BASELINE = Instant.parse("2026-12-02T08:00:00Z");

    private final GovIndicatorDefinitionRepository indicatorRepository = mock(GovIndicatorDefinitionRepository.class);
    private final GovIndicatorVersionRepository versionRepository = mock(GovIndicatorVersionRepository.class);
    private final GovIndicatorReferenceRepository referenceRepository = mock(GovIndicatorReferenceRepository.class);
    private final CatalogDomainDictionaryReadPort catalogDomains = mock(CatalogDomainDictionaryReadPort.class);
    private final CodeAssetGrantWriter codeAssetGrantWriter = mock(CodeAssetGrantWriter.class);
    private final AccessChecker accessChecker = mock(AccessChecker.class);
    private final OrganizationVisibilityService organizationVisibilityService = mock(OrganizationVisibilityService.class);
    private final IndicatorDerivationValidationService derivationValidationService = mock(
        IndicatorDerivationValidationService.class
    );
    private final IndicatorBusinessContextReadPort businessContexts = mock(IndicatorBusinessContextReadPort.class);
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final IndicatorService service = new IndicatorService(
        indicatorRepository,
        versionRepository,
        referenceRepository,
        mock(CatalogDatasetRepository.class),
        accessChecker,
        organizationVisibilityService,
        mock(QueryGateway.class),
        mock(SecuritySqlRewriter.class),
        objectMapper,
        catalogDomains,
        codeAssetGrantWriter,
        derivationValidationService,
        businessContexts,
        mock(CatalogModelServingProjectionRepository.class)
    );

    private final Map<String, GovIndicatorVersion> storedVersions = new LinkedHashMap<>();

    @BeforeEach
    void setUp() {
        storedVersions.clear();
        when(indicatorRepository.save(any(GovIndicatorDefinition.class))).thenAnswer(invocation -> {
            GovIndicatorDefinition entity = invocation.getArgument(0);
            if (entity.getId() == null) {
                entity.setId(UUID.randomUUID());
            }
            entity.setLastModifiedDate(BASELINE);
            return entity;
        });
        when(versionRepository.save(any(GovIndicatorVersion.class))).thenAnswer(invocation -> {
            GovIndicatorVersion snap = invocation.getArgument(0);
            if (snap.getId() == null) {
                snap.setId(UUID.randomUUID());
            }
            storedVersions.put(snap.getVersion(), snap);
            return snap;
        });
        when(versionRepository.findByIndicatorAndVersion(any(GovIndicatorDefinition.class), any(String.class)))
            .thenAnswer(invocation -> Optional.ofNullable(storedVersions.get(invocation.getArgument(1, String.class))));
        when(versionRepository.findByIndicatorOrderByCreatedDateDesc(any(GovIndicatorDefinition.class)))
            .thenAnswer(invocation -> new ArrayList<>(storedVersions.values()));
        when(accessChecker.resolveHighestDataLevel()).thenReturn(DataLevel.DATA_CONFIDENTIAL);
        authenticate(AuthoritiesConstants.INST_DATA_OWNER, "ROOT");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void createsAndUpdatesIndicatorWithTypedCustomAttributes() {
        IndicatorUpsertRequest createReq = baseRequest("IND_REVENUE", "营业收入");
        createReq.setCustomAttributes(
            List.of(
                new CustomAttribute("  sla_tier ", " SLA等级 ", "enum", " P0 ", true, " 核心口径保障 ", List.of("P0", "P1", "P0")),
                new CustomAttribute("refresh_interval_min", "刷新周期(分)", "NUMBER", "15.5", true, "统计刷新间隔"),
                new CustomAttribute("is_board_kpi", "是否看板核心指标", "boolean", "TRUE", false, "高层驾驶舱展示"),
                new CustomAttribute("effective_date", "生效日期", "date", "2026-12-01", false, "口径生效日"),
                new CustomAttribute("biz_remark", "业务备注", null, "含税口径", null, null)
            )
        );

        IndicatorDto created = service.create(createReq, "ROOT");
        assertThat(created.getCustomAttributes()).hasSize(5);
        assertThat(created.getCustomAttributes().get(0)).isEqualTo(
            new CustomAttribute("sla_tier", "SLA等级", "ENUM", "P0", true, "核心口径保障", List.of("P0", "P1"))
        );
        assertThat(created.getCustomAttributes().get(1).dataType()).isEqualTo("NUMBER");
        assertThat(created.getCustomAttributes().get(1).value()).isEqualTo("15.5");
        assertThat(created.getCustomAttributes().get(2).dataType()).isEqualTo("BOOLEAN");
        assertThat(created.getCustomAttributes().get(2).value()).isEqualTo("true");
        assertThat(created.getCustomAttributes().get(3).dataType()).isEqualTo("DATE");
        assertThat(created.getCustomAttributes().get(4).dataType()).isEqualTo("STRING");
        assertThat(created.getCustomAttributes().get(4).required()).isFalse();

        // Update with modified custom attributes
        GovIndicatorDefinition persisted = new GovIndicatorDefinition();
        persisted.setId(created.getId());
        persisted.setCode("IND_REVENUE");
        persisted.setName("营业收入");
        persisted.setStatus("DRAFT");
        persisted.setVersion("v1");
        persisted.setOwnerDept("ROOT");
        persisted.setDataLevel("DATA_INTERNAL");
        persisted.setLastModifiedDate(BASELINE);
        persisted.setCustomAttributes(IndicatorMapper.writeCustomAttributes(created.getCustomAttributes()));
        when(indicatorRepository.findByIdForUpdate(created.getId())).thenReturn(Optional.of(persisted));

        IndicatorUpsertRequest updateReq = baseRequest("IND_REVENUE", "营业收入(更新)");
        updateReq.setExpectedLastModifiedDate(BASELINE);
        updateReq.setCustomAttributes(
            List.of(new CustomAttribute("sla_tier", "SLA等级", "ENUM", "P1", true, "降级观察", List.of("P0", "P1")))
        );

        IndicatorDto updated = service.update(created.getId(), updateReq, "ROOT");
        assertThat(updated.getCustomAttributes()).containsExactly(
            new CustomAttribute("sla_tier", "SLA等级", "ENUM", "P1", true, "降级观察", List.of("P0", "P1"))
        );
    }

    @Test
    void rejectsBlankDuplicateInvalidTypeAndMissingRequiredCustomAttributes() {
        IndicatorUpsertRequest blankKey = baseRequest("IND_BAD_1", "空白键");
        blankKey.setCustomAttributes(List.of(new CustomAttribute("   ", "标签", "STRING", "x", false, null)));
        assertThatThrownBy(() -> service.create(blankKey, "ROOT"))
            .isInstanceOf(IndicatorRequestException.class)
            .hasMessageContaining("键不能为空");

        IndicatorUpsertRequest dupKey = baseRequest("IND_BAD_2", "重复键");
        dupKey.setCustomAttributes(
            List.of(
                new CustomAttribute("SLA_Tier", "SLA", "STRING", "P0", false, null),
                new CustomAttribute("sla_tier", "SLA2", "STRING", "P1", false, null)
            )
        );
        assertThatThrownBy(() -> service.create(dupKey, "ROOT"))
            .isInstanceOf(IndicatorRequestException.class)
            .hasMessageContaining("重复");

        IndicatorUpsertRequest badNumber = baseRequest("IND_BAD_3", "非法数值");
        badNumber.setCustomAttributes(List.of(new CustomAttribute("threshold", "阈值", "NUMBER", "not_a_number", false, null)));
        assertThatThrownBy(() -> service.create(badNumber, "ROOT"))
            .isInstanceOf(IndicatorRequestException.class)
            .hasMessageContaining("合法数值");

        IndicatorUpsertRequest badBoolean = baseRequest("IND_BAD_4", "非法布尔");
        badBoolean.setCustomAttributes(List.of(new CustomAttribute("flag", "开关", "BOOLEAN", "yes", false, null)));
        assertThatThrownBy(() -> service.create(badBoolean, "ROOT"))
            .isInstanceOf(IndicatorRequestException.class)
            .hasMessageContaining("布尔值");

        IndicatorUpsertRequest badDate = baseRequest("IND_BAD_5", "非法日期");
        badDate.setCustomAttributes(List.of(new CustomAttribute("eff_dt", "生效日", "DATE", "2026/13/99", false, null)));
        assertThatThrownBy(() -> service.create(badDate, "ROOT"))
            .isInstanceOf(IndicatorRequestException.class)
            .hasMessageContaining("合法日期");

        IndicatorUpsertRequest badEnum = baseRequest("IND_BAD_6", "非法枚举");
        badEnum.setCustomAttributes(
            List.of(new CustomAttribute("tier", "级别", "ENUM", "P9", false, null, List.of("P0", "P1")))
        );
        assertThatThrownBy(() -> service.create(badEnum, "ROOT"))
            .isInstanceOf(IndicatorRequestException.class)
            .hasMessageContaining("枚举可选范围");

        IndicatorUpsertRequest missingRequired = baseRequest("IND_BAD_7", "缺失必填");
        missingRequired.setCustomAttributes(List.of(new CustomAttribute("owner_team", "负责团队", "STRING", "  ", true, null)));
        assertThatThrownBy(() -> service.create(missingRequired, "ROOT"))
            .isInstanceOf(IndicatorRequestException.class)
            .hasMessageContaining("必填项");

        IndicatorUpsertRequest invalidType = baseRequest("IND_BAD_8", "未知类型");
        invalidType.setCustomAttributes(List.of(new CustomAttribute("ext_a", "扩展", "BINARY", "abc", false, null)));
        assertThatThrownBy(() -> service.create(invalidType, "ROOT"))
            .isInstanceOf(IndicatorRequestException.class)
            .hasMessageContaining("数据类型无效");

        IndicatorUpsertRequest tooLongKey = baseRequest("IND_BAD_9", "超长键");
        tooLongKey.setCustomAttributes(List.of(new CustomAttribute("k".repeat(65), "标签", "STRING", "v", false, null)));
        assertThatThrownBy(() -> service.create(tooLongKey, "ROOT"))
            .isInstanceOf(IndicatorRequestException.class)
            .hasMessageContaining("长度不能超过");

        IndicatorUpsertRequest tooMany = baseRequest("IND_BAD_10", "数量超限");
        List<CustomAttribute> fiftyOne = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            fiftyOne.add(new CustomAttribute("k_" + i, "名称" + i, "STRING", "v", false, null));
        }
        tooMany.setCustomAttributes(fiftyOne);
        assertThatThrownBy(() -> service.create(tooMany, "ROOT"))
            .isInstanceOf(IndicatorRequestException.class)
            .hasMessageContaining("不能超过 50 项");
    }

    @Test
    void publishCheckRejectsPersistedIndicatorWithMissingRequiredCustomAttribute() {
        GovIndicatorDefinition entity = new GovIndicatorDefinition();
        entity.setId(UUID.randomUUID());
        entity.setCode("IND_PUB_REQ");
        entity.setName("发布必填校验");
        entity.setStatus("DRAFT");
        entity.setVersion("v1");
        entity.setOwnerDept("ROOT");
        entity.setDataLevel("DATA_INTERNAL");
        entity.setCustomAttributes(
            IndicatorMapper.writeCustomAttributes(
                List.of(new CustomAttribute("audit_owner", "审计负责人", "STRING", null, true, "发布前必填"))
            )
        );

        assertThatThrownBy(() -> service.validateDefinitionForPublish(entity))
            .isInstanceOf(IndicatorConflictException.class)
            .hasMessageContaining("必填项")
            .hasMessageContaining("audit_owner");
    }

    @Test
    void preservesCustomAttributesAcrossVersionSnapshotsDiffAndRollback() {
        IndicatorUpsertRequest v1Request = baseRequest("IND_VER_ATTR", "订单转化率");
        List<CustomAttribute> v1Attrs = List.of(
            new CustomAttribute("sla_tier", "SLA等级", "ENUM", "P0", true, "核心保障", List.of("P0", "P1")),
            new CustomAttribute("target_val", "目标值", "NUMBER", "85.5", false, "年度目标")
        );
        v1Request.setCustomAttributes(v1Attrs);

        IndicatorDto created = service.create(v1Request, "ROOT");
        assertThat(storedVersions).containsKey("v1");
        assertThat(storedVersions.get("v1").getSnapshotJson()).contains("sla_tier").contains("target_val");

        // Simulate published v1, then stage revision v2 with updated custom attributes
        GovIndicatorDefinition entity = new GovIndicatorDefinition();
        entity.setId(created.getId());
        entity.setCode("IND_VER_ATTR");
        entity.setName("订单转化率");
        entity.setStatus("PUBLISHED");
        entity.setVersion("v1");
        entity.setOwnerDept("ROOT");
        entity.setDataLevel("DATA_INTERNAL");
        entity.setLastModifiedDate(BASELINE);
        entity.setCustomAttributes(IndicatorMapper.writeCustomAttributes(v1Attrs));
        when(indicatorRepository.findById(created.getId())).thenReturn(Optional.of(entity));
        when(indicatorRepository.findByIdForUpdate(created.getId())).thenReturn(Optional.of(entity));

        IndicatorUpsertRequest v2Request = baseRequest("IND_VER_ATTR", "订单转化率");
        v2Request.setExpectedLastModifiedDate(BASELINE);
        List<CustomAttribute> v2Attrs = List.of(
            new CustomAttribute("sla_tier", "SLA等级", "ENUM", "P1", true, "调整为P1", List.of("P0", "P1")),
            new CustomAttribute("effective_date", "生效日期", "DATE", "2026-12-15", false, "新口径上线")
        );
        v2Request.setCustomAttributes(v2Attrs);

        IndicatorDto stagedV2 = service.stageRevision(created.getId(), v2Request, "ROOT");
        assertThat(stagedV2.getVersion()).isEqualTo("v2");
        assertThat(stagedV2.getCustomAttributes()).isEqualTo(v2Attrs);
        assertThat(storedVersions).containsKey("v2");

        // Compare v1 vs v2 should detect customAttributes diff
        Map<String, Object> diff = service.compareVersions(created.getId(), "v1", "v2", "ROOT");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> diffRows = (List<Map<String, Object>>) diff.get("diffs");
        assertThat(diffRows)
            .anySatisfy(row -> {
                assertThat(row.get("field")).isEqualTo("customAttributes");
                assertThat(row.get("label")).isEqualTo("自定义扩展属性");
                assertThat(String.valueOf(row.get("before"))).contains("target_val");
                assertThat(String.valueOf(row.get("after"))).contains("effective_date");
            });

        // Rollback from v2 back to v1 should restore v1 custom attributes
        Map<String, Object> rollbackResult = service.rollbackToVersion(
            created.getId(),
            "v1",
            "ROOT",
            "回滚自定义属性",
            false
        );
        IndicatorDto rolledBack = (IndicatorDto) rollbackResult.get("indicator");
        assertThat(rolledBack.getVersion()).isEqualTo("v3");
        assertThat(rolledBack.getCustomAttributes()).isEqualTo(v1Attrs);
        assertThat(storedVersions).containsKey("v3");
        assertThat(storedVersions.get("v3").getSnapshotJson()).contains("target_val").doesNotContain("effective_date");
    }

    @Test
    void avoidsFalseDiffBetweenLegacyNullAndEmptyCustomAttributes() throws Exception {
        UUID id = UUID.randomUUID();
        GovIndicatorDefinition entity = new GovIndicatorDefinition();
        entity.setId(id);
        entity.setCode("IND_LEGACY_DIFF");
        entity.setName("历史指标");
        entity.setStatus("DRAFT");
        entity.setVersion("v1");
        entity.setOwnerDept("ROOT");
        entity.setDataLevel("DATA_INTERNAL");
        when(indicatorRepository.findById(id)).thenReturn(Optional.of(entity));

        GovIndicatorVersion legacyV1 = new GovIndicatorVersion();
        legacyV1.setIndicator(entity);
        legacyV1.setVersion("v1");
        legacyV1.setStatus("DRAFT");
        legacyV1.setSnapshotJson("{\"code\":\"IND_LEGACY_DIFF\",\"name\":\"历史指标\",\"status\":\"DRAFT\",\"ownerDept\":\"ROOT\",\"dataLevel\":\"DATA_INTERNAL\"}");
        storedVersions.put("v1", legacyV1);

        Map<String, Object> diff = service.compareVersions(id, "v1", "CURRENT", "ROOT");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> diffRows = (List<Map<String, Object>>) diff.get("diffs");
        assertThat(diffRows).noneMatch(row -> "customAttributes".equals(row.get("field")));
    }

    @Test
    void liquibaseChangelogRegistersCustomAttributesColumnSafely() throws Exception {
        String changelog = Files.readString(
            Path.of("src/main/resources/config/liquibase/changelog/20261202_17_indicator_custom_attributes.xml")
        );
        String master = Files.readString(Path.of("src/main/resources/config/liquibase/master.xml"));

        assertThat(changelog)
            .contains("preConditions onFail=\"MARK_RAN\"")
            .contains("tableName=\"gov_indicator_definition\"")
            .contains("columnName=\"custom_attributes\"")
            .contains("type=\"jsonb\"");
        assertThat(master)
            .contains("20261202_16_quality_alert_recovered_at.xml")
            .contains("20261202_17_indicator_custom_attributes.xml");
    }

    private IndicatorUpsertRequest baseRequest(String code, String name) {
        IndicatorUpsertRequest req = new IndicatorUpsertRequest();
        req.setCode(code);
        req.setName(name);
        req.setDefinition("测试业务口径");
        req.setOwner("tester");
        req.setOwnerDept("ROOT");
        req.setDataLevel("DATA_INTERNAL");
        return req;
    }

    private void authenticate(String role, String dept) {
        Jwt jwt = Jwt.withTokenValue("token")
            .header("alg", "none")
            .claim("preferred_username", "tester")
            .claim("dept_code", dept)
            .build();
        JwtAuthenticationToken auth = new JwtAuthenticationToken(
            jwt,
            List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority(role))
        );
        SecurityContextHolder.getContext().setAuthentication(auth);
    }
}
