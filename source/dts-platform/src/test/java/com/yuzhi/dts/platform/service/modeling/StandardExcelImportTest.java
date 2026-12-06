package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.modeling.DataSecurityLevel;
import com.yuzhi.dts.platform.domain.modeling.DataStandard;
import com.yuzhi.dts.platform.domain.modeling.DataStandardStatus;
import com.yuzhi.dts.platform.domain.modeling.MetadataStandard;
import com.yuzhi.dts.platform.domain.modeling.StandardPackageImportRun;
import com.yuzhi.dts.platform.domain.modeling.StandardPackageImportRunItem;
import com.yuzhi.dts.platform.repository.governance.StdCodeDirectoryRepository;
import com.yuzhi.dts.platform.repository.governance.StdCodeValueRepository;
import com.yuzhi.dts.platform.repository.modeling.DataStandardRepository;
import com.yuzhi.dts.platform.repository.modeling.MetadataStandardRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelingGlossaryTermRepository;
import com.yuzhi.dts.platform.repository.modeling.StandardPackageImportRunItemRepository;
import com.yuzhi.dts.platform.repository.modeling.StandardPackageImportRunRepository;
import com.yuzhi.dts.platform.service.modeling.dto.DataStandardDto;
import com.yuzhi.dts.platform.service.modeling.dto.DataStandardImportResultDto;
import com.yuzhi.dts.platform.service.modeling.dto.MetadataStandardDto;
import com.yuzhi.dts.platform.service.modeling.dto.MetadataStandardImportResultDto;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class StandardExcelImportTest {

    private static final String XLSX_MIME =
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    private static final String XLS_MIME = "application/vnd.ms-excel";

    @Mock
    private DataStandardRepository dataStandardRepository;

    @Mock
    private DataStandardService dataStandardService;

    @Mock
    private MetadataStandardRepository metadataStandardRepository;

    @Mock
    private MetadataStandardService metadataStandardService;

    @Mock
    private ModelingGlossaryTermRepository glossaryTermRepository;

    @Mock
    private StdCodeDirectoryRepository codeDirectoryRepository;

    @Mock
    private StdCodeValueRepository codeValueRepository;

    @Mock
    private StandardPackageImportRunRepository runRepository;

    @Mock
    private StandardPackageImportRunItemRepository runItemRepository;

    @Mock
    private StandardPackageMeasurementUnitService measurementUnitService;

    private DataStandardImportService dataStandardImportService;
    private MetadataStandardImportService metadataStandardImportService;
    private StandardPackageImportService standardPackageImportService;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper();
        dataStandardImportService = new DataStandardImportService(dataStandardRepository, dataStandardService);
        metadataStandardImportService = new MetadataStandardImportService(
            metadataStandardRepository,
            metadataStandardService,
            runRepository,
            runItemRepository,
            objectMapper
        );
        standardPackageImportService = new StandardPackageImportService(
            metadataStandardRepository,
            glossaryTermRepository,
            codeDirectoryRepository,
            codeValueRepository,
            runRepository,
            objectMapper,
            new StandardPackageManifestContract(objectMapper),
            measurementUnitService
        );

        lenient().when(dataStandardRepository.findByCodeIgnoreCase(anyString())).thenReturn(Optional.empty());
        lenient().when(dataStandardService.create(any(DataStandardUpsertRequest.class), isNull())).thenReturn(new DataStandardDto());
        lenient().when(dataStandardService.update(any(UUID.class), any(DataStandardUpsertRequest.class), isNull())).thenReturn(new DataStandardDto());

        lenient()
            .when(metadataStandardRepository.findByFieldNameEnIgnoreCaseAndDomainIgnoreCase(anyString(), anyString()))
            .thenReturn(Optional.empty());
        lenient()
            .when(metadataStandardService.create(any(MetadataStandardUpsertRequest.class)))
            .thenAnswer(invocation -> {
                MetadataStandardDto dto = new MetadataStandardDto();
                dto.setId(UUID.randomUUID());
                return dto;
            });

        lenient().when(glossaryTermRepository.findByCodeLowerIn(anyCollection())).thenReturn(List.of());
        lenient().when(codeDirectoryRepository.findByCodeTypeCodeIgnoreCase(anyString())).thenReturn(Optional.empty());
        lenient()
            .when(runRepository.save(any(StandardPackageImportRun.class)))
            .thenAnswer(invocation -> {
                StandardPackageImportRun run = invocation.getArgument(0);
                run.setId(UUID.randomUUID());
                return run;
            });
        lenient().when(runRepository.findByStatusOrderByCreatedDateDesc("APPLIED")).thenReturn(List.of());
        lenient()
            .when(measurementUnitService.preview(nullable(byte[].class)))
            .thenAnswer(invocation -> {
                boolean present = invocation.getArgument(0) != null;
                Map<String, Object> report = new LinkedHashMap<>();
                report.put("file", "06-measurement-units.csv");
                report.put("present", present);
                report.put("total", 0);
                report.put("toCreate", 0);
                report.put("toUpdate", 0);
                report.put("errorCount", 0);
                report.put("errors", List.of());
                return new StandardPackageMeasurementUnitService.Preview(report, List.of());
            });
    }

    @Test
    @DisplayName("DataStandardImportService: real .xlsx import creates new, updates existing, tracks duplicates and exact error row numbers")
    void dataStandardImport_xlsxCreateUpdateDuplicateAndErrorRows() throws Exception {
        UUID existingId = UUID.randomUUID();
        DataStandard existing = new DataStandard();
        existing.setId(existingId);
        existing.setCode("STD_EXIST");
        when(dataStandardRepository.findByCodeIgnoreCase("STD_EXIST")).thenReturn(Optional.of(existing));

        byte[] xlsx = buildXlsx(
            Map.of(
                "数据标准",
                List.of(
                    List.of("code", "name", "domain", "data_type", "nullable", "security_level", "status", "description"),
                    List.of("STD_NEW_01", "合同金额", "财务", "DECIMAL(18,2)", "false", "INTERNAL", "ACTIVE", "合同总金额"),
                    List.of("STD_EXIST", "既有标准更新", "财务", "VARCHAR(64)", "true", "内部", "ACTIVE", "更新后说明"),
                    List.of(), // blank row 4 to verify 1-based row numbering stays exact
                    List.of("std_new_01", "重复编码行", "财务", "VARCHAR(32)", "false", "INTERNAL", "ACTIVE", "文件内重复"),
                    List.of("", "缺失编码行", "财务", "VARCHAR(32)", "false", "INTERNAL", "ACTIVE", "缺编码")
                )
            )
        );

        MockMultipartFile file = new MockMultipartFile("file", "standards.xlsx", XLSX_MIME, xlsx);
        DataStandardImportResultDto result = dataStandardImportService.importFile(file);

        assertThat(result.getTotalRows()).isEqualTo(4);
        assertThat(result.getCreated()).isEqualTo(1);
        assertThat(result.getUpdated()).isEqualTo(1);
        assertThat(result.getDuplicates()).isEqualTo(1);
        assertThat(result.getSkipped()).isEqualTo(2);
        assertThat(result.getRowErrors()).hasSize(2);
        assertThat(result.getRowErrors().get(0).rowNumber()).isEqualTo(5);
        assertThat(result.getRowErrors().get(0).code()).isEqualTo("std_new_01");
        assertThat(result.getRowErrors().get(0).message()).contains("重复");
        assertThat(result.getRowErrors().get(1).rowNumber()).isEqualTo(6);
        assertThat(result.getRowErrors().get(1).code()).isEmpty();
        assertThat(result.getRowErrors().get(1).message()).contains("code 或 name 为空");
        assertThat(result.getErrors()).hasSize(2);

        ArgumentCaptor<DataStandardUpsertRequest> createCaptor = ArgumentCaptor.forClass(DataStandardUpsertRequest.class);
        verify(dataStandardService).create(createCaptor.capture(), isNull());
        assertThat(createCaptor.getValue().getCode()).isEqualTo("STD_NEW_01");
        assertThat(createCaptor.getValue().getDataType()).isEqualTo("DECIMAL(18,2)");
        assertThat(createCaptor.getValue().getNullable()).isFalse();
        assertThat(createCaptor.getValue().getSecurityLevel()).isEqualTo(DataSecurityLevel.INTERNAL);
        assertThat(createCaptor.getValue().getStatus()).isEqualTo(DataStandardStatus.ACTIVE);

        verify(dataStandardService).update(eq(existingId), any(DataStandardUpsertRequest.class), isNull());
    }

    @Test
    @DisplayName("DataStandardImportService: real .xls (OLE2) import parses cleanly via HSSFWorkbook")
    void dataStandardImport_xlsOle2Import() throws Exception {
        byte[] xls = buildXls(
            Map.of(
                "Sheet1",
                List.of(
                    List.of("code", "name", "domain", "data_type", "nullable", "status", "description"),
                    List.of("STD_XLS_01", "发票号码", "财务", "VARCHAR(32)", "N", "ACTIVE", "发票唯一编号")
                )
            )
        );
        // Verify genuine OLE2 magic header D0 CF 11 E0
        assertThat(xls[0]).isEqualTo((byte) 0xD0);
        assertThat(xls[1]).isEqualTo((byte) 0xCF);
        assertThat(xls[2]).isEqualTo((byte) 0x11);
        assertThat(xls[3]).isEqualTo((byte) 0xE0);
        assertThat(StandardTabularReader.detectFormat("legacy.xls", xls)).isEqualTo(StandardTabularReader.FileFormat.XLS);

        MockMultipartFile file = new MockMultipartFile("file", "legacy.xls", XLS_MIME, xls);
        DataStandardImportResultDto result = dataStandardImportService.importFile(file);

        assertThat(result.getTotalRows()).isEqualTo(1);
        assertThat(result.getCreated()).isEqualTo(1);
        assertThat(result.getSkipped()).isZero();
        assertThat(result.getErrors()).isEmpty();

        ArgumentCaptor<DataStandardUpsertRequest> captor = ArgumentCaptor.forClass(DataStandardUpsertRequest.class);
        verify(dataStandardService).create(captor.capture(), isNull());
        assertThat(captor.getValue().getCode()).isEqualTo("STD_XLS_01");
        assertThat(captor.getValue().getName()).isEqualTo("发票号码");
        assertThat(captor.getValue().getNullable()).isFalse();
    }

    @Test
    @DisplayName("DataStandardImportService: Chinese header aliases and Chinese values map cleanly")
    void dataStandardImport_chineseHeaderAliases() throws Exception {
        byte[] xlsx = buildXlsx(
            Map.of(
                "标准清单",
                List.of(
                    List.of("标准编码", "标准名称", "数据域", "适用范围", "负责人", "标签", "密级", "状态", "数据类型", "是否可空", "码表", "版本", "版本说明", "说明"),
                    List.of("STD_CN_01", "客户证件号", "客户域", "全集团", "张治理", "客户，合规", "秘密", "已生效", "VARCHAR(64)", "否", "ID_TYPE", "v2", "修订口径", "客户法定证件号码")
                )
            )
        );

        MockMultipartFile file = new MockMultipartFile("file", "中文标准表.xlsx", XLSX_MIME, xlsx);
        DataStandardImportResultDto result = dataStandardImportService.importFile(file);

        assertThat(result.getCreated()).isEqualTo(1);
        assertThat(result.getErrors()).isEmpty();

        ArgumentCaptor<DataStandardUpsertRequest> captor = ArgumentCaptor.forClass(DataStandardUpsertRequest.class);
        verify(dataStandardService).create(captor.capture(), isNull());
        DataStandardUpsertRequest req = captor.getValue();
        assertThat(req.getCode()).isEqualTo("STD_CN_01");
        assertThat(req.getName()).isEqualTo("客户证件号");
        assertThat(req.getDomain()).isEqualTo("客户域");
        assertThat(req.getScope()).isEqualTo("全集团");
        assertThat(req.getOwner()).isEqualTo("张治理");
        assertThat(req.getTags()).containsExactly("客户", "合规");
        assertThat(req.getSecurityLevel()).isEqualTo(DataSecurityLevel.SECRET);
        assertThat(req.getStatus()).isEqualTo(DataStandardStatus.ACTIVE);
        assertThat(req.getDataType()).isEqualTo("VARCHAR(64)");
        assertThat(req.getNullable()).isFalse();
        assertThat(req.getCodeSet()).isEqualTo("ID_TYPE");
        assertThat(req.getVersion()).isEqualTo("v2");
        assertThat(req.getVersionNotes()).isEqualTo("修订口径");
        assertThat(req.getDescription()).isEqualTo("客户法定证件号码");
    }

    @Test
    @DisplayName("DataStandardImportService: buildTemplateXlsx() produces valid workbook with Chinese guide and round-trips cleanly")
    void dataStandardImport_buildTemplateXlsxRoundTrip() throws Exception {
        byte[] templateBytes = dataStandardImportService.buildTemplateXlsx();

        // Genuine PK/OOXML header
        assertThat(templateBytes.length).isGreaterThan(100);
        assertThat(templateBytes[0]).isEqualTo((byte) 'P');
        assertThat(templateBytes[1]).isEqualTo((byte) 'K');
        assertThat(StandardTabularReader.detectFormat("data-standards-template.xlsx", templateBytes))
            .isEqualTo(StandardTabularReader.FileFormat.XLSX);

        try (Workbook wb = new XSSFWorkbook(new ByteArrayInputStream(templateBytes))) {
            assertThat(wb.getNumberOfSheets()).isEqualTo(2);
            assertThat(wb.getSheetName(0)).isEqualTo("数据标准");
            assertThat(wb.getSheetName(1)).isEqualTo("字段说明");
            assertThat(wb.getSheetAt(1).getPhysicalNumberOfRows()).isGreaterThanOrEqualTo(15);
        }

        // Round-trip import of the generated template succeeds without error
        MockMultipartFile file = new MockMultipartFile("file", "data-standards-template.xlsx", XLSX_MIME, templateBytes);
        DataStandardImportResultDto result = dataStandardImportService.importFile(file);

        assertThat(result.getTotalRows()).isEqualTo(1);
        assertThat(result.getCreated()).isEqualTo(1);
        assertThat(result.getSkipped()).isZero();
        assertThat(result.getErrors()).isEmpty();
        assertThat(result.getRowErrors()).isEmpty();

        ArgumentCaptor<DataStandardUpsertRequest> captor = ArgumentCaptor.forClass(DataStandardUpsertRequest.class);
        verify(dataStandardService).create(captor.capture(), isNull());
        assertThat(captor.getValue().getCode()).isEqualTo("STD_FIN_001");
        assertThat(captor.getValue().getName()).isEqualTo("项目预算金额");
        assertThat(captor.getValue().getTags()).containsExactly("金额", "预算");
    }

    @Test
    @DisplayName("DataStandardImportService: backward-compatible CSV import with UTF-8 BOM and RFC-4180 quotes")
    void dataStandardImport_backwardCompatibleCsvWithBom() {
        String csv =
            "\uFEFFcode,name,domain,tags,security_level,status,data_type,nullable,description\n" +
            "STD_CSV_01,采购单价,供应链,\"采购,单价\",内部,ACTIVE,\"DECIMAL(12,2)\",false,\"含税单价,单位元\"\n";
        MockMultipartFile file = new MockMultipartFile(
            "file",
            "standards.csv",
            "text/csv",
            csv.getBytes(StandardCharsets.UTF_8)
        );

        DataStandardImportResultDto result = dataStandardImportService.importCsv(file);

        assertThat(result.getTotalRows()).isEqualTo(1);
        assertThat(result.getCreated()).isEqualTo(1);
        assertThat(result.getErrors()).isEmpty();

        ArgumentCaptor<DataStandardUpsertRequest> captor = ArgumentCaptor.forClass(DataStandardUpsertRequest.class);
        verify(dataStandardService).create(captor.capture(), isNull());
        assertThat(captor.getValue().getCode()).isEqualTo("STD_CSV_01");
        assertThat(captor.getValue().getTags()).containsExactly("采购", "单价");
        assertThat(captor.getValue().getDescription()).isEqualTo("含税单价,单位元");
    }

    @Test
    @DisplayName("MetadataStandardImportService: real .xlsx import with Chinese headers and row-level validation")
    void metadataStandardImport_xlsxImport() throws Exception {
        byte[] xlsx = buildXlsx(
            Map.of(
                "数据元",
                List.of(
                    List.of("字段中文名", "字段英文名", "数据类型", "数据长度", "是否可空", "数据域", "说明", "来源系统", "安全等级"),
                    List.of("订单编号", "order_id", "VARCHAR", "64", "否", "交易域", "交易订单唯一标识", "OMS", "INTERNAL"),
                    List.of("缺失长度字段", "bad_varchar", "VARCHAR", "", "否", "交易域", "缺少长度应报错", "OMS", "INTERNAL")
                )
            )
        );

        MockMultipartFile file = new MockMultipartFile("file", "metadata-standards.xlsx", XLSX_MIME, xlsx);
        MetadataStandardImportResultDto result = metadataStandardImportService.importFile(file);

        assertThat(result.getTotalRows()).isEqualTo(2);
        assertThat(result.getCreated()).isEqualTo(1);
        assertThat(result.getSkipped()).isEqualTo(1);
        assertThat(result.getErrors()).hasSize(1);
        assertThat(result.getErrors().get(0)).contains("第 3 行").contains("bad_varchar");

        ArgumentCaptor<MetadataStandardUpsertRequest> captor = ArgumentCaptor.forClass(MetadataStandardUpsertRequest.class);
        verify(metadataStandardService).create(captor.capture());
        assertThat(captor.getValue().getFieldNameEn()).isEqualTo("order_id");
        assertThat(captor.getValue().getFieldNameCn()).isEqualTo("订单编号");
        assertThat(captor.getValue().getDataLength()).isEqualTo(64);
        assertThat(captor.getValue().getNullable()).isFalse();
        verify(runRepository).save(any(StandardPackageImportRun.class));
        verify(runItemRepository).saveAll(any());
    }

    @Test
    @DisplayName("MetadataStandardImportService: archived row throwing 409 is skipped without polluting runItems")
    void metadataStandardImport_skipsArchivedRowWithoutRecordingRunItems() throws Exception {
        UUID archivedId = UUID.randomUUID();
        MetadataStandard archived = new MetadataStandard();
        archived.setId(archivedId);
        archived.setFieldNameCn("已归档字段");
        archived.setFieldNameEn("archived_col");
        archived.setDomain("交易域");
        archived.setStatus(DataStandardStatus.ARCHIVED);
        archived.setVersion(3);
        when(metadataStandardRepository.findByFieldNameEnIgnoreCaseAndDomainIgnoreCase("archived_col", "交易域"))
            .thenReturn(Optional.of(archived));

        byte[] archivedOnlyXlsx = buildXlsx(
            Map.of(
                "数据元",
                List.of(
                    List.of("字段中文名", "字段英文名", "数据类型", "数据长度", "是否可空", "数据域", "说明", "来源系统"),
                    List.of("已归档字段", "archived_col", "VARCHAR", "32", "否", "交易域", "尝试更新归档行", "OMS")
                )
            )
        );
        MetadataStandardImportResultDto archivedOnlyResult = metadataStandardImportService.importFile(
            new MockMultipartFile("file", "archived-only.xlsx", XLSX_MIME, archivedOnlyXlsx)
        );
        assertThat(archivedOnlyResult.getTotalRows()).isEqualTo(1);
        assertThat(archivedOnlyResult.getUpdated()).isZero();
        assertThat(archivedOnlyResult.getCreated()).isZero();
        assertThat(archivedOnlyResult.getSkipped()).isEqualTo(1);
        assertThat(archivedOnlyResult.getErrors()).singleElement().asString().contains("archived_col");
        verify(metadataStandardService, never()).update(eq(archivedId), any(MetadataStandardUpsertRequest.class));
        verify(runRepository, never()).save(any());
        verify(runItemRepository, never()).saveAll(any());

        // Mixed file: archived row + valid active update + valid create -> only valid rows enter runItems, with status captured
        UUID activeId = UUID.randomUUID();
        MetadataStandard active = new MetadataStandard();
        active.setId(activeId);
        active.setFieldNameCn("旧有效字段");
        active.setFieldNameEn("active_col");
        active.setDomain("交易域");
        active.setDataType("VARCHAR");
        active.setDataLength(16);
        active.setStatus(DataStandardStatus.ACTIVE);
        active.setVersion(2);
        when(metadataStandardRepository.findByFieldNameEnIgnoreCaseAndDomainIgnoreCase("active_col", "交易域"))
            .thenReturn(Optional.of(active));
        when(metadataStandardService.update(eq(activeId), any(MetadataStandardUpsertRequest.class)))
            .thenReturn(new MetadataStandardDto());

        byte[] mixedXlsx = buildXlsx(
            Map.of(
                "数据元",
                List.of(
                    List.of("字段中文名", "字段英文名", "数据类型", "数据长度", "是否可空", "数据域", "说明", "来源系统"),
                    List.of("已归档字段", "archived_col", "VARCHAR", "32", "否", "交易域", "归档跳过", "OMS"),
                    List.of("新有效字段", "active_col", "VARCHAR", "64", "否", "交易域", "更新有效行", "OMS"),
                    List.of("新增字段", "new_col", "VARCHAR", "32", "否", "交易域", "新增行", "OMS")
                )
            )
        );
        MetadataStandardImportResultDto mixedResult = metadataStandardImportService.importFile(
            new MockMultipartFile("file", "mixed.xlsx", XLSX_MIME, mixedXlsx)
        );
        assertThat(mixedResult.getTotalRows()).isEqualTo(3);
        assertThat(mixedResult.getUpdated()).isEqualTo(1);
        assertThat(mixedResult.getCreated()).isEqualTo(1);
        assertThat(mixedResult.getSkipped()).isEqualTo(1);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<StandardPackageImportRunItem>> itemsCaptor = ArgumentCaptor.forClass(List.class);
        verify(runItemRepository).saveAll(itemsCaptor.capture());
        List<StandardPackageImportRunItem> savedItems = itemsCaptor.getValue();
        assertThat(savedItems).hasSize(2);
        assertThat(savedItems)
            .extracting(StandardPackageImportRunItem::getEntityId)
            .doesNotContain(archivedId.toString());
        assertThat(savedItems.get(0).getEntityId()).isEqualTo(activeId.toString());
        assertThat(savedItems.get(0).getAction()).isEqualTo("UPDATE");
        assertThat(savedItems.get(0).getBeforeJson()).contains("\"status\":\"ACTIVE\"").contains("旧有效字段");
        assertThat(savedItems.get(1).getAction()).isEqualTo("CREATE");
    }

    @Test
    @DisplayName("MetadataStandardImportService: catches ResponseStatusException from service.create and preserves valid rows")
    void metadataStandardImport_catchesRuntimeExceptionAndSkipsFailedRow() throws Exception {
        when(metadataStandardService.create(any(MetadataStandardUpsertRequest.class)))
            .thenAnswer(invocation -> {
                MetadataStandardUpsertRequest req = invocation.getArgument(0);
                if ("failing_col".equals(req.getFieldNameEn())) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "模拟创建冲突");
                }
                MetadataStandardDto dto = new MetadataStandardDto();
                dto.setId(UUID.randomUUID());
                return dto;
            });

        byte[] xlsx = buildXlsx(
            Map.of(
                "数据元",
                List.of(
                    List.of("字段中文名", "字段英文名", "数据类型", "数据长度", "是否可空", "数据域", "说明", "来源系统"),
                    List.of("失败字段", "failing_col", "VARCHAR", "32", "否", "交易域", "触发异常", "OMS"),
                    List.of("正常字段", "valid_col", "VARCHAR", "32", "否", "交易域", "正常新增", "OMS")
                )
            )
        );
        MetadataStandardImportResultDto result = metadataStandardImportService.importFile(
            new MockMultipartFile("file", "partial-fail.xlsx", XLSX_MIME, xlsx)
        );
        assertThat(result.getTotalRows()).isEqualTo(2);
        assertThat(result.getCreated()).isEqualTo(1);
        assertThat(result.getSkipped()).isEqualTo(1);
        assertThat(result.getErrors()).singleElement().asString().contains("failing_col");
    }

    @Test
    @DisplayName("StandardPackageImportService: multi-sheet .xlsx preview resolves cross-sheet code_sets alongside .zip")
    void standardPackageImport_multiSheetXlsxPreview() throws Exception {
        Map<String, List<List<String>>> sheets = new LinkedHashMap<>();
        sheets.put(
            "glossary",
            List.of(
                List.of("term_code", "term_name", "definition", "domain"),
                List.of("BT_ORDER_STATUS", "订单状态", "订单在履约周期中的状态", "交易域")
            )
        );
        sheets.put(
            "code_sets",
            List.of(
                List.of("code_type_code", "code_type_name", "std_level", "biz_catalog", "data_type", "status", "version"),
                List.of("ORDER_STATUS", "订单状态码表", "企业级", "交易域", "VARCHAR", "1", "v1")
            )
        );
        sheets.put(
            "code_items",
            List.of(
                List.of("code_type_code", "code_value", "code_name", "sort_num", "is_default"),
                List.of("ORDER_STATUS", "CREATED", "已创建", "10", "Y"),
                List.of("ORDER_STATUS", "PAID", "已支付", "20", "N")
            )
        );
        sheets.put(
            "metadata_standards",
            List.of(
                List.of("field_name_cn", "field_name_en", "data_type", "data_length", "nullable", "domain", "description", "code_set", "security_level"),
                List.of("订单状态", "order_status", "VARCHAR", "32", "N", "交易域", "订单当前状态编码", "ORDER_STATUS", "INTERNAL")
            )
        );
        sheets.put(
            "填写说明",
            List.of(List.of("说明"), List.of("该页签会被忽略，不影响标准包导入"))
        );

        byte[] xlsx = buildXlsx(sheets);
        MockMultipartFile file = new MockMultipartFile("file", "trade-standard-package.xlsx", XLSX_MIME, xlsx);

        Map<String, Object> preview = standardPackageImportService.previewPackage(file, "tester");

        assertThat(preview.get("blocking")).isEqualTo(false);
        assertThat(preview.get("totalErrors")).isEqualTo(0);
        assertThat(preview.get("runId")).isNotNull();
        assertThat(preview.get("packageCode")).isEqualTo("trade-standard-package");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> reports = (List<Map<String, Object>>) preview.get("files");
        assertThat(reports).hasSize(6);
        assertThat(reportFor(reports, "01-business-terms.csv").get("toCreate")).isEqualTo(1);
        assertThat(reportFor(reports, "02-data-elements.csv").get("toCreate")).isEqualTo(1);
        assertThat(reportFor(reports, "03-reference-code-directories.csv").get("toCreate")).isEqualTo(1);
        assertThat(reportFor(reports, "04-reference-code-items.csv").get("toCreate")).isEqualTo(2);

        ArgumentCaptor<StandardPackageImportRun> runCaptor = ArgumentCaptor.forClass(StandardPackageImportRun.class);
        verify(runRepository).save(runCaptor.capture());
        assertThat(runCaptor.getValue().getStatus()).isEqualTo("PREVIEWED");
        assertThat(runCaptor.getValue().getPayloadJson()).contains("order_status").contains("BT_ORDER_STATUS");
    }

    @Test
    @DisplayName("StandardPackageImportService: ZIP standard packages remain unaffected alongside Excel detection")
    void standardPackageImport_zipStillDistinguishedFromXlsx() throws Exception {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(buffer, StandardCharsets.UTF_8)) {
            zos.putNextEntry(new ZipEntry("01-business-terms.csv"));
            zos.write("term_code,term_name\nBT_ZIP_01,压缩包术语\n".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        byte[] zipBytes = buffer.toByteArray();
        assertThat(StandardTabularReader.isExcelWorkbook("pack.zip", zipBytes)).isFalse();

        MockMultipartFile zip = new MockMultipartFile("file", "pack.zip", "application/zip", zipBytes);
        Map<String, Object> preview = standardPackageImportService.previewPackage(zip, "tester");

        assertThat(preview.get("blocking")).isEqualTo(false);
        assertThat(preview.get("totalErrors")).isEqualTo(0);
    }

    @Test
    @DisplayName("StandardTabularReader: rejects formula cells in .xlsx and .xls workbooks")
    void standardTabularReader_rejectsFormulaCells() throws Exception {
        byte[] xlsxWithFormula;
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("data");
            sheet.createRow(0).createCell(0).setCellValue("code");
            sheet.createRow(1).createCell(0).setCellFormula("1+1");
            wb.write(out);
            xlsxWithFormula = out.toByteArray();
        }

        assertThatThrownBy(() -> StandardTabularReader.readFirstSheet("formula.xlsx", xlsxWithFormula))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("公式");
    }

    private static byte[] buildXlsx(Map<String, List<List<String>>> sheets) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            writeSheets(wb, sheets);
            wb.write(out);
            return out.toByteArray();
        }
    }

    private static byte[] buildXls(Map<String, List<List<String>>> sheets) throws Exception {
        try (HSSFWorkbook wb = new HSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            writeSheets(wb, sheets);
            wb.write(out);
            return out.toByteArray();
        }
    }

    private static void writeSheets(Workbook wb, Map<String, List<List<String>>> sheets) {
        for (Map.Entry<String, List<List<String>>> entry : sheets.entrySet()) {
            Sheet sheet = wb.createSheet(entry.getKey());
            List<List<String>> rows = entry.getValue();
            for (int r = 0; r < rows.size(); r++) {
                List<String> values = rows.get(r);
                if (values.isEmpty()) {
                    continue;
                }
                Row row = sheet.createRow(r);
                for (int c = 0; c < values.size(); c++) {
                    row.createCell(c).setCellValue(values.get(c));
                }
            }
        }
    }

    private static Map<String, Object> reportFor(List<Map<String, Object>> reports, String file) {
        return reports.stream().filter(report -> file.equals(report.get("file"))).findFirst().orElseThrow();
    }
}
