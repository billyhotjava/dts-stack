package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class ProcurementGovernanceAssetsContractTest {

    private static final String DATAGOVERNANCE_REL = "worklog/v2.2.4/s10/datagovernance";
    private static final String QUALITY_RULES_REL = "04-quality/procurement/procurement-quality-rules.json";
    private static final String MANIFEST_REL = "06-delivery/delivery-manifest.json";

    private static final Pattern YAML_TABLE_NAME_PATTERN =
        Pattern.compile("^\\s*-\\s+name:\\s+((?:ods|stg|dwd|dws|ads)_proc_[a-z0-9_]+)\\s*$");

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private static Path resolveDatagovernanceRoot() {
        Path cwd = Path.of("").toAbsolutePath().normalize();
        for (Path dir = cwd; dir != null; dir = dir.getParent()) {
            Path candidate = dir.resolve(DATAGOVERNANCE_REL);
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
        }
        return cwd.resolve(DATAGOVERNANCE_REL);
    }

    private static Set<String> loadDeclaredProcurementTables(Path dgRoot) throws IOException {
        Set<String> tables = new LinkedHashSet<>();
        for (String ymlRel : List.of(
            "03-modeling/procurement/dbt/models/sources.yml",
            "03-modeling/procurement/dbt/models/schema.yml"
        )) {
            Path ymlPath = dgRoot.resolve(ymlRel);
            assertThat(ymlPath).isRegularFile();
            for (String line : Files.readAllLines(ymlPath, StandardCharsets.UTF_8)) {
                Matcher matcher = YAML_TABLE_NAME_PATTERN.matcher(line);
                if (matcher.matches()) {
                    tables.add(matcher.group(1));
                }
            }
        }
        return tables;
    }

    private static String loadTableDefinitionText(Path dgRoot, String tableName) throws IOException {
        if (tableName.startsWith("ods_")) {
            return Files.readString(dgRoot.resolve("03-modeling/procurement/dbt/models/sources.yml"), StandardCharsets.UTF_8);
        }
        String layer;
        if (tableName.startsWith("stg_")) {
            layer = "stg";
        } else if (tableName.startsWith("dwd_")) {
            layer = "dwd";
        } else if (tableName.startsWith("dws_")) {
            layer = "dws";
        } else if (tableName.startsWith("ads_")) {
            layer = "ads";
        } else {
            throw new IllegalArgumentException("Unexpected procurement table prefix: " + tableName);
        }
        Path sqlPath = dgRoot.resolve("03-modeling/procurement/dbt/models/" + layer + "/" + tableName + ".sql");
        assertThat(sqlPath).isRegularFile();
        return Files.readString(sqlPath, StandardCharsets.UTF_8);
    }

    @Test
    void procurementQualityRulesPackParsesCleanlyCoversAllThreeThemesAndAlignsWithDbtModels() throws IOException {
        Path dgRoot = resolveDatagovernanceRoot();
        Path rulesPath = dgRoot.resolve(QUALITY_RULES_REL);
        assumeTrue(Files.isRegularFile(rulesPath), "Procurement quality rules file not found at " + rulesPath);

        JsonNode root = OBJECT_MAPPER.readTree(Files.readString(rulesPath, StandardCharsets.UTF_8));
        assertThat(root.path("version").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(root.path("rulePackCode").asText()).isNotBlank();
        assertThat(root.path("dataDomainCode").asText()).isEqualTo("PROCUREMENT");
        assertThat(root.path("dataMartCode").asText()).isEqualTo("PROCUREMENT_MART");

        for (String refKey : List.of("standardPackRef", "indicatorPackRef", "subjectDomainRef")) {
            String refPath = root.path(refKey).asText();
            assertThat(refPath).isNotBlank();
            assertThat(dgRoot.resolve(refPath)).isRegularFile();
        }

        Set<String> declaredCoveredThemes = new LinkedHashSet<>();
        root.path("coveredSubjectDomains").forEach(node -> declaredCoveredThemes.add(node.asText()));
        assertThat(declaredCoveredThemes).containsExactlyInAnyOrder(
            "PROC_PLAN_EXEC",
            "PROC_CONTRACT_SIGNING",
            "PROC_SUPPLIER_PERF"
        );

        Set<String> declaredTables = loadDeclaredProcurementTables(dgRoot);
        assertThat(declaredTables).hasSize(15);

        JsonNode rulesNode = root.path("rules");
        assertThat(rulesNode.isArray()).isTrue();
        assertThat(rulesNode.size()).isGreaterThanOrEqualTo(12);

        Set<String> ruleCodes = new LinkedHashSet<>();
        Map<String, List<JsonNode>> rulesByTheme = new LinkedHashMap<>();
        for (JsonNode rule : rulesNode) {
            String code = rule.path("code").asText();
            assertThat(code).isNotBlank();
            assertThat(ruleCodes.add(code)).as("Duplicate quality rule code: %s", code).isTrue();
            assertThat(rule.path("name").asText()).isNotBlank();
            assertThat(rule.path("category").asText()).isNotBlank();
            assertThat(rule.path("ruleType").asText()).isNotBlank();
            assertThat(rule.path("severity").asText()).isIn("ERROR", "WARN", "INFO");
            assertThat(rule.path("description").asText()).isNotBlank();

            String theme = rule.path("subjectDomainCode").asText();
            assertThat(declaredCoveredThemes).contains(theme);
            rulesByTheme.computeIfAbsent(theme, key -> new ArrayList<>()).add(rule);

            String targetTable = rule.path("targetTable").asText();
            assertThat(declaredTables).as("Rule %s targetTable must exist in dbt models/sources", code).contains(targetTable);

            String tableSqlOrSource = loadTableDefinitionText(dgRoot, targetTable);
            String referenceTable = rule.path("referenceTable").asText("");
            String referenceSqlOrSource = "";
            if (!referenceTable.isEmpty()) {
                assertThat(declaredTables)
                    .as("Rule %s referenceTable must exist in dbt models/sources", code)
                    .contains(referenceTable);
                referenceSqlOrSource = loadTableDefinitionText(dgRoot, referenceTable);
            }

            JsonNode targetColumns = rule.path("targetColumns");
            assertThat(targetColumns.isArray()).isTrue();
            assertThat(targetColumns.size()).isGreaterThan(0);
            for (JsonNode colNode : targetColumns) {
                String col = colNode.asText();
                assertThat(col).isNotBlank();
                assertThat(tableSqlOrSource.contains(col) || referenceSqlOrSource.contains(col))
                    .as("Rule %s column %s must align with %s/%s", code, col, targetTable, referenceTable)
                    .isTrue();
            }

            String checkSql = rule.path("checkSql").asText();
            assertThat(checkSql).isNotBlank();
            assertThat(checkSql.toUpperCase()).contains("SELECT");
            assertThat(checkSql.toUpperCase()).doesNotContain("LIMIT 1000");

            String dbtTestRef = rule.path("dbtTestRef").asText("");
            if (!dbtTestRef.isEmpty()) {
                String filePart = dbtTestRef.contains("#") ? dbtTestRef.substring(0, dbtTestRef.indexOf('#')) : dbtTestRef;
                assertThat(dgRoot.resolve(filePart))
                    .as("Rule %s dbtTestRef target must exist: %s", code, filePart)
                    .isRegularFile();
            }
        }

        // Verify all 3 themes have comprehensive domain rules
        assertThat(rulesByTheme.keySet()).containsExactlyInAnyOrder(
            "PROC_PLAN_EXEC",
            "PROC_CONTRACT_SIGNING",
            "PROC_SUPPLIER_PERF"
        );
        assertThat(rulesByTheme.get("PROC_PLAN_EXEC").size()).isGreaterThanOrEqualTo(5);
        assertThat(rulesByTheme.get("PROC_CONTRACT_SIGNING").size()).isGreaterThanOrEqualTo(4);
        assertThat(rulesByTheme.get("PROC_SUPPLIER_PERF").size()).isGreaterThanOrEqualTo(3);

        // Theme-specific required rule invariants
        String allRulesJson = Files.readString(rulesPath, StandardCharsets.UTF_8);
        assertThat(allRulesJson)
            .contains("planned_amount_wan")
            .contains("executed_amount_wan")
            .contains("resp_dept_code")
            .contains("contract_key")
            .contains("signing_stage_code")
            .contains("signed_amount_wan")
            .contains("paid_amount_wan")
            .contains("composite_score")
            .contains("on_time_delivery_orders")
            .contains("total_delivery_orders");
    }

    @Test
    void procurementDashboardsParseCleanlyWithValidComponentsAndDepartmentScopeSecurity() throws IOException {
        Path dgRoot = resolveDatagovernanceRoot();
        assumeTrue(Files.isDirectory(dgRoot), "Datagovernance directory not found at " + dgRoot);

        Map<String, List<String>> expectedScreens = Map.of(
            "05-applications/procurement/screen-proc-plan-execution.json",
            List.of("screen-proc-plan-execution", "ads_proc_plan_exec_kpi", "dwd_proc_plan_exec_detail"),
            "05-applications/procurement/screen-proc-contract-progress.json",
            List.of("screen-proc-contract-progress", "ads_proc_contract_signing_kpi", "dwd_proc_contract_signing_detail"),
            "05-applications/procurement/screen-proc-supplier-performance.json",
            List.of("screen-proc-supplier-performance", "ads_proc_supplier_perf_kpi", "dwd_proc_supplier_fulfillment_detail")
        );

        for (Map.Entry<String, List<String>> entry : expectedScreens.entrySet()) {
            Path screenPath = dgRoot.resolve(entry.getKey());
            assertThat(screenPath).isRegularFile();

            JsonNode screen = OBJECT_MAPPER.readTree(Files.readString(screenPath, StandardCharsets.UTF_8));
            String expectedId = entry.getValue().get(0);
            String expectedAdsModel = entry.getValue().get(1);
            String expectedDwdModel = entry.getValue().get(2);

            assertThat(screen.path("schemaVersion").asInt()).isGreaterThanOrEqualTo(2);
            assertThat(screen.path("id").asText()).isEqualTo(expectedId);
            assertThat(screen.path("name").asText()).isNotBlank();
            assertThat(screen.path("width").asInt()).isGreaterThan(0);
            assertThat(screen.path("height").asInt()).isGreaterThan(0);

            JsonNode globals = screen.path("globalVariables");
            assertThat(globals.isArray()).isTrue();
            Set<String> globalKeys = new LinkedHashSet<>();
            globals.forEach(varNode -> globalKeys.add(varNode.path("key").asText()));
            assertThat(globalKeys).contains("deptCodes");

            JsonNode components = screen.path("components");
            assertThat(components.isArray()).isTrue();
            assertThat(components.size()).isGreaterThanOrEqualTo(10);

            Set<String> componentIds = new LinkedHashSet<>();
            int sqlComponentCount = 0;
            StringBuilder allQueries = new StringBuilder();
            for (JsonNode component : components) {
                String compId = component.path("id").asText();
                assertThat(compId).isNotBlank();
                assertThat(componentIds.add(compId))
                    .as("Duplicate component id %s in %s", compId, entry.getKey())
                    .isTrue();
                assertThat(component.path("type").asText()).isNotBlank();
                assertThat(component.path("width").asInt()).isGreaterThan(0);
                assertThat(component.path("height").asInt()).isGreaterThan(0);

                JsonNode dataSource = component.path("dataSource");
                if (!dataSource.isMissingNode() && "sql".equalsIgnoreCase(dataSource.path("type").asText())) {
                    sqlComponentCount++;
                    assertThat(dataSource.path("securityField").asText()).isEqualTo("resp_dept_code");
                    JsonNode sqlConfig = dataSource.path("sqlConfig");
                    assertThat(sqlConfig.path("databaseId").asText()).isEqualTo("{{DATABASE_ID}}");
                    String query = sqlConfig.path("query").asText();
                    assertThat(query).isNotBlank();
                    assertThat(query).contains("IN ({{deptCodes}})");
                    allQueries.append(query).append('\n');

                    Set<String> boundVars = new LinkedHashSet<>();
                    sqlConfig.path("parameterBindings").forEach(binding -> boundVars.add(binding.path("variableKey").asText()));
                    assertThat(boundVars).contains("deptCodes");
                }
            }

            assertThat(sqlComponentCount).isGreaterThanOrEqualTo(7);
            assertThat(allQueries.toString()).contains(expectedAdsModel).contains(expectedDwdModel);
        }
    }

    @Test
    void deliveryManifestRegistersAllProcurementGovernanceAssetsWithMatchingSha256() throws IOException {
        Path dgRoot = resolveDatagovernanceRoot();
        Path manifestPath = dgRoot.resolve(MANIFEST_REL);
        assumeTrue(Files.isRegularFile(manifestPath), "Delivery manifest not found at " + manifestPath);

        JsonNode manifest = OBJECT_MAPPER.readTree(Files.readString(manifestPath, StandardCharsets.UTF_8));

        // Verify modelPackages.procurement package & qualityRules registration
        JsonNode procPkg = manifest.path("modelPackages").path("procurement");
        assertThat(procPkg.isMissingNode()).isFalse();
        verifyManifestFileEntry(dgRoot, procPkg.path("package").asText(), procPkg.path("sha256").asText(), procPkg.path("sizeBytes"));

        JsonNode qualityRulesEntry = procPkg.path("qualityRules");
        assertThat(qualityRulesEntry.isMissingNode()).isFalse();
        assertThat(qualityRulesEntry.path("file").asText()).isEqualTo(QUALITY_RULES_REL);
        verifyManifestFileEntry(
            dgRoot,
            qualityRulesEntry.path("file").asText(),
            qualityRulesEntry.path("sha256").asText(),
            qualityRulesEntry.path("sizeBytes")
        );

        // Verify all procurement entries in files[] exist with matching SHA-256 and sizeBytes
        Set<String> registeredProcurementFiles = new LinkedHashSet<>();
        for (JsonNode item : manifest.path("files")) {
            String relFile = item.path("file").asText("");
            if (relFile.contains("/procurement/") || relFile.contains("proc-")) {
                registeredProcurementFiles.add(relFile);
                verifyManifestFileEntry(dgRoot, relFile, item.path("sha256").asText(), item.path("sizeBytes"));
            }
        }

        assertThat(registeredProcurementFiles).contains(
            "01-planning/procurement/procurement-subject-domain.json",
            "01-planning/procurement/procurement-data-standards.json",
            "01-planning/procurement/procurement-indicator-standards.json",
            "02-ingestion/procurement/procurement-ods-templates.json",
            QUALITY_RULES_REL,
            "05-applications/procurement/screen-proc-plan-execution.json",
            "05-applications/procurement/screen-proc-contract-progress.json",
            "05-applications/procurement/screen-proc-supplier-performance.json",
            "06-delivery/packages/procurement/procurement-dbt-model-20261202-r1-integrated.zip",
            "06-delivery/packages/procurement/procurement-dbt-model-20261202-r1-integrated.zip.sha256",
            "06-delivery/packages/procurement/procurement-integrated-build-evidence-20261202-r1.json"
        );
    }

    private static void verifyManifestFileEntry(Path dgRoot, String relPath, String expectedSha256, JsonNode sizeNode)
        throws IOException {
        assertThat(relPath).isNotBlank();
        assertThat(expectedSha256).matches("[0-9a-f]{64}");
        Path resolved = dgRoot.resolve(relPath).normalize();
        assertThat(resolved).as("Manifest asset must exist: %s", relPath).isRegularFile();
        byte[] bytes = Files.readAllBytes(resolved);
        String actualSha256 = ModelPackageChecksum.sha256(bytes);
        assertThat(actualSha256).as("SHA-256 mismatch for %s", relPath).isEqualTo(expectedSha256);
        if (!sizeNode.isMissingNode() && sizeNode.isNumber()) {
            assertThat(bytes.length).as("sizeBytes mismatch for %s", relPath).isEqualTo(sizeNode.asInt());
        }
    }
}
