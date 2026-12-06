package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.governance.StdCodeDirectory;
import com.yuzhi.dts.platform.domain.governance.StdCodeValue;
import com.yuzhi.dts.platform.domain.modeling.DataSecurityLevel;
import com.yuzhi.dts.platform.domain.modeling.DataStandardStatus;
import com.yuzhi.dts.platform.domain.modeling.MetadataStandard;
import com.yuzhi.dts.platform.domain.modeling.ModelingGlossaryTerm;
import com.yuzhi.dts.platform.domain.modeling.StandardPackageImportRun;
import com.yuzhi.dts.platform.domain.modeling.StandardPackageImportRunItem;
import com.yuzhi.dts.platform.repository.governance.StdCodeDirectoryRepository;
import com.yuzhi.dts.platform.repository.governance.StdCodeMappingRepository;
import com.yuzhi.dts.platform.repository.governance.StdCodeValueRepository;
import com.yuzhi.dts.platform.repository.modeling.MetadataStandardRepository;
import com.yuzhi.dts.platform.repository.modeling.MetadataStandardVersionRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelingGlossaryTermRepository;
import com.yuzhi.dts.platform.repository.modeling.StandardPackageImportRunItemRepository;
import com.yuzhi.dts.platform.repository.modeling.StandardPackageImportRunRepository;
import com.yuzhi.dts.platform.service.governance.GovernanceReferenceCodePackageService;
import com.yuzhi.dts.platform.service.modeling.dto.MetadataStandardDto;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class StandardPackageApplyServiceTest {

    @Mock
    private StandardPackageImportRunRepository runRepository;

    @Mock
    private StandardPackageImportRunItemRepository runItemRepository;

    @Mock
    private ModelingGlossaryTermRepository glossaryTermRepository;

    @Mock
    private MetadataStandardRepository metadataStandardRepository;

    @Mock
    private MetadataStandardService metadataStandardService;

    @Mock
    private MetadataStandardVersionRepository metadataStandardVersionRepository;

    @Mock
    private StdCodeDirectoryRepository codeDirectoryRepository;

    @Mock
    private StdCodeValueRepository codeValueRepository;

    @Mock
    private StdCodeMappingRepository codeMappingRepository;

    @Mock
    private StandardPackageMeasurementUnitService measurementUnitService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private StandardPackageApplyService service;

    @BeforeEach
    void setUp() {
        service = new StandardPackageApplyService(
            runRepository,
            runItemRepository,
            glossaryTermRepository,
            metadataStandardRepository,
            metadataStandardService,
            new GovernanceReferenceCodePackageService(
                codeDirectoryRepository,
                codeValueRepository,
                codeMappingRepository
            ),
            objectMapper,
            measurementUnitService,
            metadataStandardVersionRepository
        );
        lenient().when(measurementUnitService.apply(anyList(), anyString())).thenReturn(List.of());
    }

    private StandardPackageImportRun previewedRun(UUID runId, String payloadJson) {
        StandardPackageImportRun run = new StandardPackageImportRun();
        run.setId(runId);
        run.setPackageName("test.zip");
        run.setSource("UPLOAD");
        run.setStatus("PREVIEWED");
        run.setPreviewJson("{\"blocking\":false}");
        run.setPayloadJson(payloadJson);
        return run;
    }

    @Test
    @DisplayName("apply：按依赖序入库并记录 before-image，run 置 APPLIED")
    void apply_fullPackage_persistsAllTypesInOrder() {
        UUID runId = UUID.randomUUID();
        String payload =
            "{" +
            "\"terms\":[{\"code\":\"T1\",\"name\":\"术语一\",\"status\":\"DRAFT\"}]," +
            "\"elements\":[{\"fieldNameCn\":\"性别\",\"fieldNameEn\":\"gender\",\"dataType\":\"VARCHAR\",\"dataLength\":1," +
            "\"nullable\":false,\"domain\":\"人口\",\"description\":\"d\",\"sourceSystem\":\"MDM\",\"codeSet\":\"GENDER\",\"securityLevel\":\"INTERNAL\"}]," +
            "\"codeDirectories\":[{\"codeTypeCode\":\"GENDER\",\"codeTypeName\":\"性别代码\",\"status\":1}]," +
            "\"codeItems\":[{\"codeTypeCode\":\"GENDER\",\"codeValue\":\"1\",\"codeName\":\"男\"}]," +
            "\"codeMappings\":[{\"codeTypeCode\":\"GENDER\",\"sourceSystem\":\"LEGACY\",\"sourceCode\":\"M\",\"standardCode\":\"1\"}]" +
            "}";
        when(runRepository.findById(runId)).thenReturn(Optional.of(previewedRun(runId, payload)));
        when(glossaryTermRepository.findByCodeLowerIn(anyCollection())).thenReturn(List.of());
        when(glossaryTermRepository.save(any(ModelingGlossaryTerm.class))).thenAnswer(inv -> {
            ModelingGlossaryTerm term = inv.getArgument(0);
            term.setId(UUID.randomUUID());
            return term;
        });
        when(codeDirectoryRepository.findByCodeTypeCodeIgnoreCase("GENDER")).thenReturn(Optional.empty());
        when(codeDirectoryRepository.save(any(StdCodeDirectory.class))).thenAnswer(inv -> inv.getArgument(0));
        when(codeValueRepository.findByCodeTypeIdOrderBySortNumAscCodeValueAsc("GENDER")).thenReturn(List.of());
        AtomicLong itemIds = new AtomicLong(100);
        when(codeValueRepository.save(any(StdCodeValue.class))).thenAnswer(inv -> {
            StdCodeValue value = inv.getArgument(0);
            value.setItemId(itemIds.incrementAndGet());
            return value;
        });
        when(metadataStandardRepository.findByFieldNameEnIgnoreCaseAndDomainIgnoreCase("gender", "人口")).thenReturn(Optional.empty());
        MetadataStandardDto dto = new MetadataStandardDto();
        dto.setId(UUID.randomUUID());
        when(metadataStandardService.create(any(MetadataStandardUpsertRequest.class))).thenReturn(dto);
        when(codeMappingRepository.findByCodeTypeIdOrderBySourceSysAsc("GENDER")).thenReturn(List.of());
        when(codeMappingRepository.save(any())).thenAnswer(inv -> {
            var mapping = (com.yuzhi.dts.platform.domain.governance.StdCodeMapping) inv.getArgument(0);
            mapping.setMapId(9L);
            return mapping;
        });

        Map<String, Object> result = service.apply(runId, "tester");

        assertThat(result.get("status")).isEqualTo("APPLIED");
        assertThat(result.get("totalCreated")).isEqualTo(5);
        assertThat(result.get("totalUpdated")).isEqualTo(0);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<StandardPackageImportRunItem>> captor = ArgumentCaptor.forClass(List.class);
        verify(runItemRepository).saveAll(captor.capture());
        List<StandardPackageImportRunItem> items = captor.getValue();
        assertThat(items).hasSize(5);
        assertThat(items.get(0).getEntityType()).isEqualTo("TERM");
        assertThat(items.get(1).getEntityType()).isEqualTo("CODE_DIRECTORY");
        assertThat(items.get(2).getEntityType()).isEqualTo("CODE_VALUE");
        assertThat(items.get(3).getEntityType()).isEqualTo("ELEMENT");
        assertThat(items.get(4).getEntityType()).isEqualTo("CODE_MAPPING");
        assertThat(items).allSatisfy(item -> assertThat(item.getAction()).isEqualTo("CREATE"));
        ArgumentCaptor<ModelingGlossaryTerm> termCaptor = ArgumentCaptor.forClass(ModelingGlossaryTerm.class);
        verify(glossaryTermRepository).save(termCaptor.capture());
        assertThat(termCaptor.getValue().getStatus()).isEqualTo("DRAFT");

        ArgumentCaptor<StandardPackageImportRun> runCaptor = ArgumentCaptor.forClass(StandardPackageImportRun.class);
        verify(runRepository).save(runCaptor.capture());
        assertThat(runCaptor.getValue().getStatus()).isEqualTo("APPLIED");
    }

    @Test
    void apply_measurementUnitsUsesTheVersionedPackageAdapter() {
        UUID runId = UUID.randomUUID();
        UUID unitId = UUID.randomUUID();
        String payload =
            """
            {"measurementUnits":[{"code":"M","name":"米","symbol":"m","quantityKind":"LENGTH","conversionFactor":1,"precision":3}]}
            """;
        when(runRepository.findById(runId)).thenReturn(Optional.of(previewedRun(runId, payload)));
        when(measurementUnitService.apply(anyList(), eq("tester")))
            .thenReturn(
                List.of(
                    new StandardPackageMeasurementUnitService.Change(
                        unitId.toString(),
                        "CREATE",
                        Map.of("_appliedVersion", 1, "_appliedChecksum", "checksum")
                    )
                )
            );

        Map<String, Object> result = service.apply(runId, "tester");

        assertThat(result.get("totalCreated")).isEqualTo(1);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<StandardPackageImportRunItem>> captor = ArgumentCaptor.forClass(List.class);
        verify(runItemRepository).saveAll(captor.capture());
        assertThat(captor.getValue())
            .singleElement()
            .satisfies(item -> {
                assertThat(item.getEntityType()).isEqualTo("MEASUREMENT_UNIT");
                assertThat(item.getBeforeJson()).contains("_appliedChecksum");
            });
    }

    @Test
    @DisplayName("apply：preview 存在错误时拒绝")
    void apply_blockingPreview_throws() {
        UUID runId = UUID.randomUUID();
        StandardPackageImportRun run = previewedRun(runId, "{}");
        run.setPreviewJson("{\"blocking\":true}");
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));

        assertThatThrownBy(() -> service.apply(runId, "tester"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("校验报告存在错误");
        verify(runItemRepository, never()).saveAll(anyCollection());
    }

    @Test
    @DisplayName("apply：已应用的 run 不可重复应用")
    void apply_alreadyApplied_throws() {
        UUID runId = UUID.randomUUID();
        StandardPackageImportRun run = previewedRun(runId, "{}");
        run.setStatus("APPLIED");
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));

        assertThatThrownBy(() -> service.apply(runId, "tester"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("不可重复应用");
    }

    @Test
    @DisplayName("rollback：CREATE 删除、UPDATE 还原、缺失实体跳过，run 置 ROLLED_BACK")
    void rollback_deletesCreatesRestoresUpdatesSkipsMissing() throws Exception {
        UUID runId = UUID.randomUUID();
        StandardPackageImportRun run = previewedRun(runId, "{}");
        run.setStatus("APPLIED");
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));

        UUID createdTermId = UUID.randomUUID();
        StandardPackageImportRunItem createItem = new StandardPackageImportRunItem();
        createItem.setRunId(runId);
        createItem.setSeq(2);
        createItem.setEntityType("TERM");
        createItem.setEntityId(createdTermId.toString());
        createItem.setAction("CREATE");

        UUID updatedTermId = UUID.randomUUID();
        StandardPackageImportRunItem updateItem = new StandardPackageImportRunItem();
        updateItem.setRunId(runId);
        updateItem.setSeq(1);
        updateItem.setEntityType("TERM");
        updateItem.setEntityId(updatedTermId.toString());
        updateItem.setAction("UPDATE");
        updateItem.setBeforeJson(objectMapper.writeValueAsString(Map.of("code", "OLD", "name", "旧名称", "status", "ACTIVE")));

        StandardPackageImportRunItem missingItem = new StandardPackageImportRunItem();
        missingItem.setRunId(runId);
        missingItem.setSeq(3);
        missingItem.setEntityType("CODE_VALUE");
        missingItem.setEntityId("999");
        missingItem.setAction("CREATE");

        when(runItemRepository.findByRunIdOrderBySeqDesc(runId)).thenReturn(List.of(missingItem, createItem, updateItem));
        when(codeValueRepository.existsById(999L)).thenReturn(false);
        when(glossaryTermRepository.existsById(createdTermId)).thenReturn(true);
        ModelingGlossaryTerm existingTerm = new ModelingGlossaryTerm();
        existingTerm.setId(updatedTermId);
        existingTerm.setCode("NEW");
        existingTerm.setName("新名称");
        when(glossaryTermRepository.findById(updatedTermId)).thenReturn(Optional.of(existingTerm));
        lenient().when(glossaryTermRepository.save(any(ModelingGlossaryTerm.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = service.rollback(runId, "tester");

        assertThat(result.get("deleted")).isEqualTo(1);
        assertThat(result.get("restored")).isEqualTo(1);
        assertThat(String.valueOf(result.get("skipped"))).contains("999");
        verify(glossaryTermRepository).deleteById(createdTermId);
        assertThat(existingTerm.getCode()).isEqualTo("OLD");
        assertThat(existingTerm.getName()).isEqualTo("旧名称");

        ArgumentCaptor<StandardPackageImportRun> runCaptor = ArgumentCaptor.forClass(StandardPackageImportRun.class);
        verify(runRepository).save(runCaptor.capture());
        assertThat(runCaptor.getValue().getStatus()).isEqualTo("ROLLED_BACK");
    }

    @Test
    @DisplayName("rollback：已回滚的 run 幂等返回，不报错")
    void rollback_alreadyRolledBack_isIdempotent() {
        UUID runId = UUID.randomUUID();
        StandardPackageImportRun run = previewedRun(runId, "{}");
        run.setStatus("ROLLED_BACK");
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));

        Map<String, Object> result = service.rollback(runId, "tester");

        assertThat(result.get("status")).isEqualTo("ROLLED_BACK");
        assertThat(String.valueOf(result.get("message"))).contains("已回滚");
        verify(runRepository, never()).save(any());
    }

    @Test
    @DisplayName("rollback：本次导入创建的数据元直接删除，不触发页面引用保护")
    void rollback_createdElement_usesRepositoryDelete() {
        UUID runId = UUID.randomUUID();
        StandardPackageImportRun run = previewedRun(runId, "{}");
        run.setStatus("APPLIED");
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));

        UUID elementId = UUID.randomUUID();
        StandardPackageImportRunItem createElement = new StandardPackageImportRunItem();
        createElement.setRunId(runId);
        createElement.setSeq(1);
        createElement.setEntityType("ELEMENT");
        createElement.setEntityId(elementId.toString());
        createElement.setAction("CREATE");

        when(runItemRepository.findByRunIdOrderBySeqDesc(runId)).thenReturn(List.of(createElement));
        when(metadataStandardRepository.existsById(elementId)).thenReturn(true);

        Map<String, Object> result = service.rollback(runId, "tester");

        assertThat(result.get("deleted")).isEqualTo(1);
        var inOrder = org.mockito.Mockito.inOrder(metadataStandardVersionRepository, metadataStandardRepository);
        inOrder.verify(metadataStandardVersionRepository).deleteByStandardId(elementId);
        inOrder.verify(metadataStandardRepository).deleteById(elementId);
        verify(metadataStandardService, never()).delete(any(UUID.class));
    }

    @Test
    @DisplayName("rollback：更新数据元还原 status 并记录 ROLLBACK 版本快照")
    void rollback_updatedElement_restoresStatusAndRecordsSnapshot() throws Exception {
        UUID runId = UUID.randomUUID();
        StandardPackageImportRun run = previewedRun(runId, "{}");
        run.setStatus("APPLIED");
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));

        UUID elementId = UUID.randomUUID();
        MetadataStandard beforeEntity = new MetadataStandard();
        beforeEntity.setId(elementId);
        beforeEntity.setFieldNameCn("旧性别");
        beforeEntity.setFieldNameEn("gender");
        beforeEntity.setDataType("VARCHAR");
        beforeEntity.setDataLength(8);
        beforeEntity.setNullable(false);
        beforeEntity.setDomain("人口");
        beforeEntity.setDescription("旧描述");
        beforeEntity.setSourceSystem("MDM");
        beforeEntity.setSecurityLevel(DataSecurityLevel.INTERNAL);
        beforeEntity.setStatus(DataStandardStatus.ACTIVE);
        beforeEntity.setVersion(2);

        Map<String, Object> beforeImage = MetadataStandardCsvSupport.elementImage(beforeEntity);
        assertThat(beforeImage.get("status")).isEqualTo("ACTIVE");

        StandardPackageImportRunItem updateItem = new StandardPackageImportRunItem();
        updateItem.setRunId(runId);
        updateItem.setSeq(1);
        updateItem.setEntityType("ELEMENT");
        updateItem.setEntityId(elementId.toString());
        updateItem.setAction("UPDATE");
        updateItem.setBeforeJson(objectMapper.writeValueAsString(beforeImage));

        MetadataStandard currentEntity = new MetadataStandard();
        currentEntity.setId(elementId);
        currentEntity.setFieldNameCn("新性别");
        currentEntity.setFieldNameEn("gender");
        currentEntity.setDataType("VARCHAR");
        currentEntity.setDataLength(16);
        currentEntity.setNullable(true);
        currentEntity.setDomain("人口");
        currentEntity.setDescription("新描述");
        currentEntity.setStatus(DataStandardStatus.DRAFT);
        currentEntity.setVersion(3);

        when(runItemRepository.findByRunIdOrderBySeqDesc(runId)).thenReturn(List.of(updateItem));
        when(metadataStandardRepository.findById(elementId)).thenReturn(Optional.of(currentEntity));
        when(metadataStandardRepository.save(any(MetadataStandard.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = service.rollback(runId, "tester");

        assertThat(result.get("restored")).isEqualTo(1);
        assertThat(currentEntity.getFieldNameCn()).isEqualTo("旧性别");
        assertThat(currentEntity.getStatus()).isEqualTo(DataStandardStatus.ACTIVE);
        assertThat(currentEntity.getVersion()).isEqualTo(2);
        verify(metadataStandardRepository).save(currentEntity);
        verify(metadataStandardService).recordSnapshot(eq(currentEntity), eq("ROLLBACK"), anyString());
    }

    @Test
    @DisplayName("rollback：本次导入创建的计量单位写入停用版本，不计为物理删除")
    void rollback_createdMeasurementUnit_reportsDeactivation() throws Exception {
        UUID runId = UUID.randomUUID();
        StandardPackageImportRun run = previewedRun(runId, "{}");
        run.setStatus("APPLIED");
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));

        UUID unitId = UUID.randomUUID();
        StandardPackageImportRunItem createUnit = new StandardPackageImportRunItem();
        createUnit.setRunId(runId);
        createUnit.setSeq(1);
        createUnit.setEntityType("MEASUREMENT_UNIT");
        createUnit.setEntityId(unitId.toString());
        createUnit.setAction("CREATE");
        createUnit.setBeforeJson(
            objectMapper.writeValueAsString(Map.of("_appliedVersion", 1, "_appliedChecksum", "checksum"))
        );

        when(runItemRepository.findByRunIdOrderBySeqDesc(runId)).thenReturn(List.of(createUnit));
        when(measurementUnitService.rollbackCreate(eq(unitId), any(), eq("tester"))).thenReturn(true);

        Map<String, Object> result = service.rollback(runId, "tester");

        assertThat(result.get("deleted")).isEqualTo(0);
        assertThat(result.get("deactivated")).isEqualTo(1);
        verify(measurementUnitService).rollbackCreate(eq(unitId), any(), eq("tester"));
        ArgumentCaptor<StandardPackageImportRun> runCaptor = ArgumentCaptor.forClass(StandardPackageImportRun.class);
        verify(runRepository).save(runCaptor.capture());
        assertThat(runCaptor.getValue().getSummary()).contains("停用 1");
    }

    @Test
    @DisplayName("apply：数据元已存在时走更新并记录 before-image")
    void apply_existingElement_recordsUpdateImage() {
        UUID runId = UUID.randomUUID();
        String payload =
            "{\"elements\":[{\"fieldNameCn\":\"性别\",\"fieldNameEn\":\"gender\",\"dataType\":\"VARCHAR\",\"dataLength\":1," +
            "\"nullable\":false,\"domain\":\"人口\",\"description\":\"d\",\"sourceSystem\":\"MDM\",\"securityLevel\":\"INTERNAL\"}]}";
        when(runRepository.findById(runId)).thenReturn(Optional.of(previewedRun(runId, payload)));

        com.yuzhi.dts.platform.domain.modeling.MetadataStandard existing = new com.yuzhi.dts.platform.domain.modeling.MetadataStandard();
        UUID elementId = UUID.randomUUID();
        existing.setId(elementId);
        existing.setFieldNameCn("旧性别");
        existing.setFieldNameEn("gender");
        existing.setDomain("人口");
        when(metadataStandardRepository.findByFieldNameEnIgnoreCaseAndDomainIgnoreCase("gender", "人口")).thenReturn(Optional.of(existing));
        when(metadataStandardService.update(any(UUID.class), any(MetadataStandardUpsertRequest.class))).thenReturn(new MetadataStandardDto());

        Map<String, Object> result = service.apply(runId, "tester");

        assertThat(result.get("totalUpdated")).isEqualTo(1);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<StandardPackageImportRunItem>> captor = ArgumentCaptor.forClass(List.class);
        verify(runItemRepository).saveAll(captor.capture());
        StandardPackageImportRunItem item = captor.getValue().get(0);
        assertThat(item.getAction()).isEqualTo("UPDATE");
        assertThat(item.getEntityId()).isEqualTo(elementId.toString());
        assertThat(item.getBeforeJson()).contains("旧性别");
        verify(metadataStandardService).update(any(UUID.class), any(MetadataStandardUpsertRequest.class));
    }
}
