package com.yuzhi.dts.common.audit;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** S10DC-152: every action code the platform emits is registered exactly once. */
class AuditActionCatalogIntegrityTest {

    private static final Path REPO = Paths.get(System.getProperty("user.dir")).getParent().getParent();
    private static final String CANONICAL = "source/dts-common/src/main/resources/config/audit-action-catalog.json";
    private static final List<String> FALLBACKS = List.of(
        "source/dts-platform/src/main/docker/dts-common-fallback/src/main/resources/config/audit-action-catalog.json",
        "source/dts-admin/src/main/docker/dts-common-fallback/src/main/resources/config/audit-action-catalog.json"
    );
    /** First string argument of the platform audit helpers, e.g. auditAction("CODE", ...). */
    private static final Pattern LITERAL_ACTION = Pattern.compile(
        "\\b(?:auditAction|auditActionStrict|recordAction|recordStrict|record|auditDenied|audit)\\s*\\(\\s*\"([A-Z][A-Z0-9_]{3,})\""
    );
    /** Helpers that take the actor first, e.g. recordAs(actor, "CODE", ...) or permissionAudit.denied(actor, "CODE", ...). */
    private static final Pattern ACTOR_FIRST_ACTION = Pattern.compile(
        "\\b(?:recordAs|denied|success)\\s*\\(\\s*[^,;()]+(?:\\([^()]*\\))?[^,;()]*,\\s*\"([A-Z][A-Z0-9_]{3,})\""
    );
    /** Literals passed to local helpers that build the final code themselves (checked via DERIVED_CODES). */
    private static final Set<String> NOT_ACTION_CODES = Set.of(
        "APPROVED", "CREATE", "UPDATE", "EXECUTE", "MODELING_DATA_MART_", "MODELING_SUBJECT_DOMAIN_"
    );
    /** Codes assembled at runtime from a prefix plus an operation or status. */
    private static final Set<String> DERIVED_CODES = Set.of(
        "DEV_SCRIPT_CREATE",
        "DEV_SCRIPT_UPDATE",
        "DEV_SCRIPT_EXECUTE",
        "MODELING_DATA_MART_CURRENT",
        "MODELING_DATA_MART_RETIRED",
        "MODELING_SUBJECT_DOMAIN_CURRENT",
        "MODELING_SUBJECT_DOMAIN_RETIRED",
        "MODELING_BUSINESS_PROCESS_LIST",
        "MODELING_BUSINESS_PROCESS_CREATE",
        "MODELING_BUSINESS_PROCESS_DELETE",
        "SPRINT64_PROCESS_LIST",
        "SPRINT64_PROCESS_CREATE",
        "SPRINT64_PROCESS_DELETE"
    );

    private static Map<String, Integer> codeCounts(String relativePath) throws IOException {
        JsonNode root = new ObjectMapper().readTree(REPO.resolve(relativePath).toFile());
        Map<String, Integer> counts = new TreeMap<>();
        for (JsonNode section : root.path("sections")) {
            for (JsonNode entry : section.path("entries")) {
                for (JsonNode action : entry.path("actions")) {
                    counts.merge(action.path("code").asText().trim().toUpperCase(), 1, Integer::sum);
                }
            }
        }
        return counts;
    }

    @Test
    void canonicalCatalogDefinesEveryCodeOnce() throws IOException {
        Map<String, Integer> duplicates = new HashMap<>();
        codeCounts(CANONICAL).forEach((code, count) -> {
            if (count > 1) duplicates.put(code, count);
        });
        assertThat(duplicates).isEmpty();
    }

    @Test
    void dockerFallbackCopiesMatchTheCanonicalCatalog() throws IOException {
        String canonical = Files.readString(REPO.resolve(CANONICAL));
        for (String fallback : FALLBACKS) {
            assertThat(Files.readString(REPO.resolve(fallback))).as(fallback).isEqualTo(canonical);
        }
    }

    @Test
    void everyActionCodeEmittedByThePlatformIsRegistered() throws IOException {
        Set<String> registered = codeCounts(CANONICAL).keySet();
        Set<String> emitted = new TreeSet<>(DERIVED_CODES);
        List<Path> sources = new ArrayList<>();
        try (Stream<Path> files = Files.walk(REPO.resolve("source/dts-platform/src/main/java"))) {
            files.filter(path -> path.toString().endsWith(".java")).forEach(sources::add);
        }
        for (Path source : sources) {
            String text = Files.readString(source);
            for (Pattern pattern : List.of(LITERAL_ACTION, ACTOR_FIRST_ACTION)) {
                Matcher matcher = pattern.matcher(text);
                while (matcher.find()) {
                    if (!NOT_ACTION_CODES.contains(matcher.group(1))) emitted.add(matcher.group(1));
                }
            }
        }
        assertThat(emitted).hasSizeGreaterThan(DERIVED_CODES.size());
        Set<String> missing = new TreeSet<>(emitted);
        missing.removeAll(registered);
        assertThat(missing).isEmpty();
    }
}
