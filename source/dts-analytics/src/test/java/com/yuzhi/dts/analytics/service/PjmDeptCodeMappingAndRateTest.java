package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Contract & S-F5 seed verification for PJM canonical department code mapping (V225-F3 / F5/S4/T03).
 *
 * <p>Covers TC11 (1:1 exact mapping including DTS- local codes, no hierarchy recursion, invalid/unmapped rejection),
 * TC12 (multi-dept & institute-wide completion rate = 43.75% without double-counting shared projects),
 * and TC22 (local DTS- department zero-data then visible after mapping).
 */
class PjmDeptCodeMappingAndRateTest {

    private static final Pattern VALID_DEPT_CODE = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$");

    private static Path pjmDbtRoot() {
        Path direct = Path.of("worklog/v2.2.4/s10/datagovernance/03-modeling/pjm/dbt");
        if (Files.isDirectory(direct)) {
            return direct;
        }
        return Path.of("../../worklog/v2.2.4/s10/datagovernance/03-modeling/pjm/dbt").normalize();
    }

    @Test
    void seedCsvEnforcesExactOneToOneCanonicalDeptCodesIncludingDtsLocalCodes() throws Exception {
        Path csvPath = pjmDbtRoot().resolve("seeds/pjm_dept_code_mapping.csv");
        assertThat(csvPath).exists();

        List<String> lines = Files.readAllLines(csvPath, StandardCharsets.UTF_8).stream()
            .filter(l -> !l.isBlank())
            .toList();
        assertThat(lines).hasSizeGreaterThan(10);
        assertThat(lines.getFirst()).isEqualTo("biz_dept_name,dept_code,dept_name,dept_source,is_active,remark");

        Map<String, String> nameToCode = new HashMap<>();
        Set<String> activeCodes = new HashSet<>();
        boolean hasMdm = false;
        boolean hasLocalDts = false;

        for (int i = 1; i < lines.size(); i++) {
            String[] parts = lines.get(i).split(",", -1);
            assertThat(parts).hasSize(6);
            String bizDeptName = parts[0].trim();
            String deptCode = parts[1].trim();
            String deptSource = parts[3].trim();
            boolean isActive = Boolean.parseBoolean(parts[4].trim());

            assertThat(bizDeptName).isNotBlank();
            assertThat(deptCode).matches(VALID_DEPT_CODE);
            assertThat(nameToCode).doesNotContainKey(bizDeptName);
            nameToCode.put(bizDeptName, deptCode);

            assertThat(deptSource).isIn("MDM", "LOCAL_DTS");
            if ("LOCAL_DTS".equals(deptSource)) {
                assertThat(deptCode).startsWith("DTS-");
                hasLocalDts = true;
            } else {
                hasMdm = true;
            }
            if (isActive) {
                assertThat(activeCodes.add(deptCode))
                    .as("active dept_code %s must be unique (1:1 exact mapping)", deptCode)
                    .isTrue();
            }
        }

        assertThat(hasMdm).isTrue();
        assertThat(hasLocalDts).isTrue();
        // Verify all 10 PJM fixture departments are mapped cleanly
        assertThat(nameToCode.keySet()).contains(
            "总体室", "控制室", "动力室", "制导室", "软件室",
            "结构室", "电源室", "电子室", "测控室", "试验室"
        );
    }

    @Test
    void dbtModelsAndTestsExposeCanonicalDeptCodeAndNumeratorDenominatorColumns() throws Exception {
        Path root = pjmDbtRoot();
        String dwdNode = Files.readString(root.resolve("models/dwd/biz_dwd_project_node_v2.sql"), StandardCharsets.UTF_8);
        String dwsProgress = Files.readString(root.resolve("models/dws/biz_dws_progress_monthly_v2.sql"), StandardCharsets.UTF_8);
        String validTest = Files.readString(root.resolve("tests/test_pjm_dept_code_mapping_valid.sql"), StandardCharsets.UTF_8);
        String rateTest = Files.readString(root.resolve("tests/test_pjm_cross_dept_rate_recomputation.sql"), StandardCharsets.UTF_8);
        String fixtureSql = Files.readString(root.resolve("tests/fixtures/verify_pjm_dept_mapping_and_rate_4375.sql"), StandardCharsets.UTF_8);

        assertThat(dwdNode)
            .contains("ref('pjm_dept_code_mapping')")
            .contains("resp_dept_code")
            .contains("project_code");

        assertThat(dwsProgress)
            .contains("resp_dept_code")
            .contains("project_code")
            .contains("completed_task_count")
            .contains("total_task_count")
            .contains("milestone_completed_count")
            .contains("milestone_total_count");

        assertThat(validTest).contains("severity='error'").contains("UNMAPPED_PROJECT_NODE_DEPT");
        assertThat(rateTest).contains("severity='error'").contains("SHARED_PROJECT_DOUBLE_COUNTED");
        assertThat(fixtureSql).contains("43.75").contains("DTS-LOCAL-SPECIAL");
    }

    @Test
    void sf5SeedSampleRecomputesExact4375PercentWithoutDoubleCountingSharedProjects() throws Exception {
        Map<String, String> deptMapping = loadActiveMapping(pjmDbtRoot().resolve("seeds/pjm_dept_code_mapping.csv"));

        record TaskRow(String nodeId, String projectCode, String rawDept, boolean completed, int amount) {}

        // Exact S-F5 16-row baseline:
        // Dept A (总体室 -> DEPT-ZTS): 10 rows, 4 completed, amount 100 -> 40.00%, includes shared PRJ-SHARED-01
        // Dept B (控制室 -> DEPT-KZS):  6 rows, 3 completed, amount  90 -> 50.00%, includes shared PRJ-SHARED-01
        List<TaskRow> rows = new ArrayList<>(List.of(
            new TaskRow("N01", "PRJ-SHARED-01", "总体室", true, 10),
            new TaskRow("N02", "PRJ-SHARED-01", "总体室", false, 10),
            new TaskRow("N03", "PRJ-A-01", "总体室", true, 10),
            new TaskRow("N04", "PRJ-A-01", "总体室", true, 10),
            new TaskRow("N05", "PRJ-A-01", "总体室", true, 10),
            new TaskRow("N06", "PRJ-A-01", "总体室", false, 10),
            new TaskRow("N07", "PRJ-A-01", "总体室", false, 10),
            new TaskRow("N08", "PRJ-A-01", "总体室", false, 10),
            new TaskRow("N09", "PRJ-A-01", "总体室", false, 10),
            new TaskRow("N10", "PRJ-A-01", "总体室", false, 10),
            new TaskRow("N11", "PRJ-SHARED-01", "控制室", true, 15),
            new TaskRow("N12", "PRJ-SHARED-01", "控制室", false, 15),
            new TaskRow("N13", "PRJ-B-01", "控制室", true, 15),
            new TaskRow("N14", "PRJ-B-01", "控制室", true, 15),
            new TaskRow("N15", "PRJ-B-01", "控制室", false, 15),
            new TaskRow("N16", "PRJ-B-01", "控制室", false, 15)
        ));

        record DwsSummary(String projectCode, String respDeptCode, int completedTasks, int totalTasks, int amount) {}

        // Group into DWS grain: project_code × resp_dept_code
        Map<String, DwsSummary> dws = new HashMap<>();
        for (TaskRow row : rows) {
            String code = deptMapping.get(row.rawDept());
            assertThat(code).as("dept %s must map to canonical code", row.rawDept()).isNotNull();
            String key = row.projectCode() + "|" + code;
            dws.merge(
                key,
                new DwsSummary(row.projectCode(), code, row.completed() ? 1 : 0, 1, row.amount()),
                (a, b) -> new DwsSummary(
                    a.projectCode(),
                    a.respDeptCode(),
                    a.completedTasks() + b.completedTasks(),
                    a.totalTasks() + b.totalTasks(),
                    a.amount() + b.amount()
                )
            );
        }

        // 1. Dept A alone: 10 tasks, 4 completed, 2 projects, amount 100, 40.00%
        var deptA = aggregateForDepts(dws.values(), Set.of("DEPT-ZTS"));
        assertThat(deptA.totalTasks()).isEqualTo(10);
        assertThat(deptA.completedTasks()).isEqualTo(4);
        assertThat(deptA.distinctProjects()).isEqualTo(2);
        assertThat(deptA.amount()).isEqualTo(100);
        assertThat(deptA.completionRatePct()).isEqualByComparingTo("40.00");

        // 2. Dept B alone: 6 tasks, 3 completed, 2 projects, amount 90, 50.00%
        var deptB = aggregateForDepts(dws.values(), Set.of("DEPT-KZS"));
        assertThat(deptB.totalTasks()).isEqualTo(6);
        assertThat(deptB.completedTasks()).isEqualTo(3);
        assertThat(deptB.distinctProjects()).isEqualTo(2);
        assertThat(deptB.amount()).isEqualTo(90);
        assertThat(deptB.completionRatePct()).isEqualByComparingTo("50.00");

        // 3. Multi-dept (A ∪ B) & Institute-wide: 16 tasks, 7 completed, 3 distinct projects, amount 190, exact 43.75%
        var mergedAB = aggregateForDepts(dws.values(), Set.of("DEPT-ZTS", "DEPT-KZS"));
        assertThat(mergedAB.totalTasks()).isEqualTo(16);
        assertThat(mergedAB.completedTasks()).isEqualTo(7);
        assertThat(mergedAB.distinctProjects()).isEqualTo(3); // PRJ-SHARED-01 NOT double-counted!
        assertThat(mergedAB.amount()).isEqualTo(190);
        assertThat(mergedAB.completionRatePct()).isEqualByComparingTo("43.75");

        // 4. TC22: Local DTS- department has 0 rows initially, then sees mapped rows once populated
        var localEmpty = aggregateForDepts(dws.values(), Set.of("DTS-LOCAL-SPECIAL"));
        assertThat(localEmpty.totalTasks()).isZero();
        String localCode = deptMapping.get("专项攻关组");
        assertThat(localCode).isEqualTo("DTS-LOCAL-SPECIAL");
        dws.put("PRJ-LOCAL-01|" + localCode, new DwsSummary("PRJ-LOCAL-01", localCode, 1, 1, 50));
        var localPopulated = aggregateForDepts(dws.values(), Set.of("DTS-LOCAL-SPECIAL"));
        assertThat(localPopulated.totalTasks()).isEqualTo(1);
        assertThat(localPopulated.completionRatePct()).isEqualByComparingTo("100.00");

        // 5. TC11: Unmapped business department resolves to null (rejected by dbt test, excluded from DEPTS)
        assertThat(deptMapping.get("未知外部部门")).isNull();
    }

    private record AggregatedMetrics(int totalTasks, int completedTasks, int distinctProjects, int amount, BigDecimal completionRatePct) {}

    private AggregatedMetrics aggregateForDepts(Iterable<? extends Object> rows, Set<String> allowedDeptCodes) {
        int total = 0;
        int completed = 0;
        int amount = 0;
        Set<String> projects = new HashSet<>();
        for (Object obj : rows) {
            try {
                String code = (String) obj.getClass().getMethod("respDeptCode").invoke(obj);
                if (!allowedDeptCodes.contains(code)) {
                    continue;
                }
                total += (int) obj.getClass().getMethod("totalTasks").invoke(obj);
                completed += (int) obj.getClass().getMethod("completedTasks").invoke(obj);
                amount += (int) obj.getClass().getMethod("amount").invoke(obj);
                projects.add((String) obj.getClass().getMethod("projectCode").invoke(obj));
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        }
        BigDecimal rate = total == 0
            ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
            : BigDecimal.valueOf(completed * 100L).divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP);
        return new AggregatedMetrics(total, completed, projects.size(), amount, rate);
    }

    private Map<String, String> loadActiveMapping(Path csvPath) throws Exception {
        Map<String, String> out = new HashMap<>();
        List<String> lines = Files.readAllLines(csvPath, StandardCharsets.UTF_8);
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] parts = line.split(",", -1);
            if (Boolean.parseBoolean(parts[4].trim())) {
                out.put(parts[0].trim(), parts[1].trim());
            }
        }
        return out;
    }
}
