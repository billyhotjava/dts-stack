package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.StandardPackageImportRunRepository;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class StandardPackageBuiltinServiceTest {

    @Mock
    private StandardPackageImportService importService;

    @Mock
    private StandardPackageApplyService applyService;

    @Mock
    private StandardPackageImportRunRepository runRepository;

    private StandardPackageBuiltinService service;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper();
        service = new StandardPackageBuiltinService(
            importService,
            applyService,
            runRepository,
            objectMapper,
            new StandardPackageManifestContract(objectMapper)
        );
        lenient().when(runRepository.findByStatusOrderByCreatedDateDesc("APPLIED")).thenReturn(List.of());
    }

    @Test
    @DisplayName("listBuiltin：清单含 4 个国标包与海上风电 RES-01 标准包且条目计数与资源一致")
    void listBuiltin_returnsManifestWithCounts() {
        List<Map<String, Object>> packages = service.listBuiltin();

        assertThat(packages).hasSize(5);
        Map<String, Object> gender = packages.stream().filter(p -> "gbt-2261-gender".equals(p.get("code"))).findFirst().orElseThrow();
        assertThat(gender.get("standardNo")).isEqualTo("GB/T 2261.1-2003");
        assertThat(gender.get("packageVersion")).isEqualTo("1.0.0");
        assertThat(gender.get("contentChecksum")).isNotNull();
        assertThat(gender.get("installed")).isEqualTo(false);
        @SuppressWarnings("unchecked")
        Map<String, Integer> counts = (Map<String, Integer>) gender.get("entryCounts");
        assertThat(counts.get("04-reference-code-items.csv")).isEqualTo(4);

        Map<String, Object> region = packages.stream().filter(p -> "gbt-2260-region".equals(p.get("code"))).findFirst().orElseThrow();
        @SuppressWarnings("unchecked")
        Map<String, Integer> regionCounts = (Map<String, Integer>) region.get("entryCounts");
        assertThat(regionCounts.get("04-reference-code-items.csv")).isEqualTo(34);

        Map<String, Object> common = packages.stream().filter(p -> "common-data-elements".equals(p.get("code"))).findFirst().orElseThrow();
        assertThat(common).containsEntry("dependencyReady", false).containsKey("installedVersion");
        assertThat(packages.stream().map(p -> String.valueOf(p.get("code"))).toList()).contains("common-data-elements", "wind-res-01-standards");

        Map<String, Object> wind = packages.stream().filter(p -> "wind-res-01-standards".equals(p.get("code"))).findFirst().orElseThrow();
        assertThat(wind).containsEntry("standardNo", "WIND-RES-01").containsEntry("dependencyReady", true);
        @SuppressWarnings("unchecked")
        Map<String, Integer> windCounts = (Map<String, Integer>) wind.get("entryCounts");
        assertThat(windCounts.get("01-business-terms.csv")).isEqualTo(16);
        assertThat(windCounts.get("02-data-elements.csv")).isEqualTo(201);
        assertThat(windCounts.get("03-reference-code-directories.csv")).isEqualTo(3);
        assertThat(windCounts.get("04-reference-code-items.csv")).isEqualTo(20);
        assertThat(windCounts.get("06-measurement-units.csv")).isEqualTo(17);
    }

    @Test
    @DisplayName("install：preview 无阻塞错误时自动 apply")
    void install_appliesWhenPreviewClean() {
        UUID runId = UUID.randomUUID();
        when(importService.preview(anyMap(), eq("gbt-2261-gender"), eq("BUILTIN"), anyString()))
            .thenReturn(Map.of("blocking", false, "runId", runId.toString()));
        when(applyService.apply(eq(runId), anyString())).thenReturn(Map.of("status", "APPLIED", "totalCreated", 5));

        Map<String, Object> result = service.install("gbt-2261-gender", "tester");

        assertThat(result.get("applied")).isEqualTo(true);
        assertThat(result.get("status")).isEqualTo("APPLIED");
        assertThat(result.get("packageName")).isEqualTo("性别代码");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, byte[]>> entries = ArgumentCaptor.forClass(Map.class);
        verify(importService).preview(entries.capture(), eq("gbt-2261-gender"), eq("BUILTIN"), eq("tester"));
        assertThat(entries.getValue()).containsKey("manifest.json");
        StandardPackageManifestContract.Manifest manifest = new StandardPackageManifestContract(new ObjectMapper())
            .parsePackage(entries.getValue().get("manifest.json"));
        assertThat(manifest.packageCode()).isEqualTo("gbt-2261-gender");
        assertThat(manifest.files()).containsKeys("03-reference-code-directories.csv", "04-reference-code-items.csv");
    }

    @Test
    @DisplayName("install：未知包代码拒绝（防路径遍历）")
    void install_unknownCode_throws() {
        assertThatThrownBy(() -> service.install("../etc/passwd", "tester"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("内置标准包不存在");
    }

    @Test
    @DisplayName("install：依赖包未安装时在 preview 前拒绝")
    void install_missingDependencies_rejectsBeforePreview() {
        assertThatThrownBy(() -> service.install("common-data-elements", "tester"))
            .isInstanceOfSatisfying(
                StandardPackageContractException.class,
                error -> assertThat(error.code()).isEqualTo("MANIFEST_DEPENDENCY_MISSING")
            );
        verify(importService, never()).preview(anyMap(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("install：preview 有错误时不入库并返回报告")
    void install_blockingPreview_returnsReportWithoutApply() {
        when(importService.preview(anyMap(), eq("gbt-4658-education"), eq("BUILTIN"), anyString()))
            .thenReturn(Map.of("blocking", true, "runId", UUID.randomUUID().toString(), "totalErrors", 2));

        Map<String, Object> result = service.install("gbt-4658-education", "tester");

        assertThat(result.get("applied")).isEqualTo(false);
        assertThat(result).containsKey("preview");
        org.mockito.Mockito.verify(applyService, org.mockito.Mockito.never()).apply(any(UUID.class), anyString());
    }

    @Test
    @DisplayName("wind-res-01-standards：201 项数据元、17 项物理单位零报错通过校验且与接入侧字典一致")
    void windRes01StandardPackage_validatesElementsUnitsAndMatchesIngestionDictionary() throws Exception {
        byte[] elementsBytes = getClass()
            .getResourceAsStream("/standard-packages/wind-res-01-standards/02-data-elements.csv")
            .readAllBytes();
        String[] lines = new String(elementsBytes, java.nio.charset.StandardCharsets.UTF_8).split("\\r?\\n");
        List<String> headers = CsvUtils.parseCsvLine(CsvUtils.stripBom(lines[0]));
        Map<String, Integer> headerIndex = new java.util.LinkedHashMap<>();
        for (int i = 0; i < headers.size(); i++) {
            headerIndex.put(headers.get(i).trim().toLowerCase(java.util.Locale.ROOT), i);
        }
        int validElements = 0;
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].isBlank()) continue;
            List<String> cols = CsvUtils.parseCsvLine(lines[i]);
            MetadataStandardCsvSupport.ElementRow row = MetadataStandardCsvSupport.buildPackageElementRow(key -> {
                Integer idx = headerIndex.get(key);
                return idx != null && idx < cols.size() && !cols.get(idx).isBlank() ? cols.get(idx).trim() : null;
            });
            assertThat(row.hasError()).as("line %d: %s", i + 1, row.error()).isFalse();
            validElements++;
        }
        assertThat(validElements).isEqualTo(201);

        var unitApp = org.mockito.Mockito.mock(com.yuzhi.dts.platform.service.governance.MeasurementUnitApplicationService.class);
        when(unitApp.list()).thenReturn(List.of());
        var unitService = new StandardPackageMeasurementUnitService(unitApp);
        byte[] unitBytes = getClass()
            .getResourceAsStream("/standard-packages/wind-res-01-standards/06-measurement-units.csv")
            .readAllBytes();
        var unitPreview = unitService.preview(unitBytes);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> unitErrors = (List<Map<String, Object>>) unitPreview.report().get("errors");
        assertThat(unitErrors).isEmpty();
        assertThat(unitPreview.payload()).hasSize(17);

        var dictionary = getClass().getResourceAsStream("/wind/res-01-dictionary.tsv");
        var mapping = getClass().getResourceAsStream("/standard-packages/wind-res-01-standards/res-01-mapping.csv");
        var ingestion = java.nio.file.Path.of("../dts-ingestion/src/main/resources/wind/res-01.tsv");
        assertThat(ingestion).isRegularFile();
        var ing = java.nio.file.Files.readAllLines(ingestion);
        var plt = new String(dictionary.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).lines().toList();
        var source = new String(mapping.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).lines().toList();
        assertThat(source).hasSize(202);
        assertThat(plt).hasSameSizeAs(source);
        assertThat(ing).hasSameSizeAs(source);
        for (int i = 1; i < source.size(); i++) {
            var row = CsvUtils.parseCsvLine(source.get(i));
            String code = row.get(0), status = row.get(5), name = row.get(6);
            assertThat(plt.get(i).split("\t", -1)).as("%s platform", code)
                .containsExactly(String.valueOf(i), code, row.get(1), row.get(2), row.get(4), name, row.get(7), status);
            assertThat(ing.get(i).split("\t", -1)).as("%s ingestion", code)
                .containsExactly(code, row.get(1), row.get(3), status.equals("PENDING") ? "待释义" : name, row.get(7), status);
        }
    }
}
