package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.governance.QualitySqlScopeValidator;
import java.util.*;
import java.util.regex.Pattern;

/** Complements dbt dependency reconciliation with the complete physical SQL read set. */
public final class ModelingSqlReadSetGuard {
    private ModelingSqlReadSetGuard() {}
    /**
     * Imported dbt staging SQL routinely reaches 50-90k characters and parses in 0.4-1 s, so the shared 2 s parse
     * timeout rejected it intermittently under load (S106). A timeout here still denies; only the budget differs.
     */
    static final int PARSE_TIMEOUT_MILLIS = 15_000;
    private static final Pattern STATIC_REFERENCE = Pattern.compile("\\{\\{\\s*(?:ref|source)\\s*\\(\\s*(['\"])[A-Za-z_][A-Za-z0-9_]*\\1(?:\\s*,\\s*(['\"])[A-Za-z_][A-Za-z0-9_]*\\2)?\\s*\\)\\s*}}", Pattern.CASE_INSENSITIVE);
    public static void requireDeclared(String sql, Collection<String> physicalReferences) {
        requireDeclared(sql, physicalReferences, ModelingSafeMacroLibrary.EMPTY, true);
    }

    /** Resolves the same static dbt reference subset after its read set has been admitted. */
    static String resolveStaticSelect(String sql, java.util.function.Function<String, String> model,
        java.util.function.BiFunction<String, String, String> source) {
        return resolveStaticSelect(sql,model,source,ModelingSafeMacroLibrary.EMPTY);
    }

    static String resolveStaticSelect(String sql,java.util.function.Function<String,String> model,
        java.util.function.BiFunction<String,String,String> source,ModelingSafeMacroLibrary macros) {
        return resolveStaticSelectWithShape(sql, model, source, macros).sql();
    }

    record ResolvedSelect(String sql, QualitySqlScopeValidator.ModelingQueryShape shape) {}

    static QualitySqlScopeValidator.ModelingQueryShape inspectShape(String sql, ModelingSafeMacroLibrary macros) {
        return requireDeclared(sql, List.of(), macros == null ? ModelingSafeMacroLibrary.EMPTY : macros, false);
    }

    static ResolvedSelect resolveStaticSelectWithShape(String sql,java.util.function.Function<String,String> model,
        java.util.function.BiFunction<String,String,String> source,ModelingSafeMacroLibrary macros) {
        // Direct physical reads would bypass the immutable input snapshot, so this context admits templates only.
        var shape = requireDeclared(sql,List.of(),macros,true);
        String normalized = macros.expand(stripConfig(sql));
        var references = Pattern.compile("\\{\\{\\s*(ref|source)\\s*\\(\\s*(['\"])([A-Za-z_][A-Za-z0-9_]*)\\2"
            + "(?:\\s*,\\s*(['\"])([A-Za-z_][A-Za-z0-9_]*)\\4)?\\s*\\)\\s*}}", Pattern.CASE_INSENSITIVE).matcher(normalized);
        StringBuilder result = new StringBuilder();
        while (references.find()) {
            String replacement;
            if ("source".equalsIgnoreCase(references.group(1))) {
                if (references.group(5) == null) throw denied("来源引用缺少表名");
                replacement = source.apply(references.group(3), references.group(5));
            } else {
                if (references.group(5) != null) throw denied("运行预算暂不支持跨工程ref，请在当前工程明确来源");
                replacement = model.apply(references.group(3));
            }
            references.appendReplacement(result, java.util.regex.Matcher.quoteReplacement(replacement));
        }
        references.appendTail(result);
        if (result.indexOf("{{")>=0 || result.indexOf("{%")>=0 || result.indexOf("{#")>=0) throw denied(UNRESOLVED_JINJA);
        return new ResolvedSelect(result.toString(), shape);
    }

    static String rewriteStaticSources(String sql,java.util.function.BiFunction<String,String,String> source) {
        return rewriteStaticSources(sql,source,ModelingSafeMacroLibrary.EMPTY);
    }

    static String rewriteStaticSources(String sql,java.util.function.BiFunction<String,String,String> source,
        ModelingSafeMacroLibrary macros) {
        requireDeclared(sql,List.of(),macros,true);
        var matcher=Pattern.compile("\\{\\{\\s*source\\s*\\(\\s*(['\"])([A-Za-z_][A-Za-z0-9_]*)\\1\\s*,\\s*(['\"])([A-Za-z_][A-Za-z0-9_]*)\\3\\s*\\)\\s*}}",
            Pattern.CASE_INSENSITIVE).matcher(macros.expand(sql));
        var result=new StringBuilder();
        while(matcher.find()) matcher.appendReplacement(result,java.util.regex.Matcher.quoteReplacement(source.apply(matcher.group(2),matcher.group(4))));
        matcher.appendTail(result);
        return result.toString();
    }

    static String configPrefix(String sql) {
        stripConfig(sql); // Validate the original literal-only configuration before preserving it.
        var matcher=Pattern.compile("(?s)\\{\\{\\s*config\\s*\\((.*?)\\)\\s*}}").matcher(sql);
        var result=new StringBuilder();
        while(matcher.find()) result.append(matcher.group()).append('\n');
        return result.toString();
    }
    static String withoutConfig(String sql) { return stripConfig(sql); }

    static List<String> staticUniqueKey(String sql) {
        String config=configPrefix(sql);
        var key=Pattern.compile("\\bunique_key\\s*=\\s*(\\[[^]]*]|'[^']*'|\"[^\"]*\")").matcher(config);
        List<String> result=new ArrayList<>();
        while(key.find()) {
            result.clear();
            var names=Pattern.compile("(['\"])([A-Za-z_][A-Za-z0-9_]*)\\1").matcher(key.group(1));
            while(names.find()) result.add(names.group(2));
        }
        return List.copyOf(result);
    }
    /** Same check with the artifact path added to the reason, so a failed build names the file. */
    private static void requireDeclared(String sql, Collection<String> physicalReferences, ModelingSafeMacroLibrary macros, String path, boolean checkTables) {
        try {
            requireDeclared(sql, physicalReferences, macros, checkTables);
        } catch (ModelSpecException failure) {
            if (!CODE.equals(failure.code())) throw failure;
            throw located(failure, path);
        }
    }
    private static QualitySqlScopeValidator.ModelingQueryShape requireDeclared(String sql, Collection<String> physicalReferences, ModelingSafeMacroLibrary macros, boolean checkTables) {
        Set<String> allowed = new HashSet<>();
        if (physicalReferences != null) physicalReferences.forEach(ref -> { if (ref != null) allowed.add(normalize(ref)); });
        // Safe expression macros are inlined first so the relations they wrap are still verified below.
        var matcher = STATIC_REFERENCE.matcher(macros.expand(stripConfig(Objects.toString(sql, ""))));
        StringBuilder resolved = new StringBuilder();
        int ordinal = 0;
        while (matcher.find()) {
            String placeholder = "f9_declared_" + UUID.randomUUID().toString().replace("-", "") + "_" + ordinal++;
            allowed.add(placeholder);
            matcher.appendReplacement(resolved, placeholder);
        }
        matcher.appendTail(resolved);
        // Dynamic Jinja is handled by the existing dbt compiler; it cannot establish an authorization read set.
        if (resolved.indexOf("{{") >= 0 || resolved.indexOf("{#") >= 0 || resolved.indexOf("{%") >= 0) {
            throw denied(UNRESOLVED_JINJA);
        }
        QualitySqlScopeValidator.ModelingQueryShape shape;
        try {
            shape = QualitySqlScopeValidator.modelingQueryShape(resolved.toString(), PARSE_TIMEOUT_MILLIS);
        } catch (IllegalArgumentException failure) {
            throw denied(failure instanceof QualitySqlScopeValidator.ModelingReadSetRejected
                ? PLACEHOLDER.matcher(failure.getMessage()).replaceAll("{{ ref(...) }}") : "SQL 无法解析");
        }
        if (!checkTables) return shape;
        List<String> undeclared = shape.tables().stream().map(ModelingSqlReadSetGuard::normalize)
            .filter(table -> !allowed.contains(table)).distinct().sorted().toList();
        if (!undeclared.isEmpty()) {
            String shown = String.join("、", undeclared.subList(0, Math.min(5, undeclared.size())));
            throw denied("引用了未声明的表 " + shown + (undeclared.size() > 5 ? " 等 " + undeclared.size() + " 张" : "") + "，请先在模型来源中声明");
        }
        return shape;
    }
    private static String stripConfig(String sql) {
        var blocks = Pattern.compile("(?s)\\{\\{\\s*config\\s*\\((.*?)\\)\\s*}}").matcher(sql);
        StringBuilder result = new StringBuilder();
        while (blocks.find()) {
            new ConfigLiterals(blocks.group(1)).validate();
            blocks.appendReplacement(result, "");
        }
        blocks.appendTail(result);
        return result.toString();
    }
    /** Parses inert literals only; macro calls, operators and hook configuration cannot enter SQL. */
    private static final class ConfigLiterals {
        private static final Set<String> KEYS = Set.of("materialized", "alias", "schema", "database", "tags", "meta", "unique_key", "dts_columns", "dts_primary_keys", "dts_ods_landing", "dts_reuse_existing");
        private final String input;
        private int offset;
        ConfigLiterals(String input) { this.input = input; }
        void validate() {
            whitespace();
            while (offset < input.length()) {
                String key = word();
                if (!KEYS.contains(key)) throw denied("config 中的配置项 " + key + " 不在允许范围内");
                expect('=');
                if (Set.of("dts_ods_landing", "dts_reuse_existing").contains(key)) {
                    if (!Set.of("true", "false").contains(word().toLowerCase(Locale.ROOT))) throw configDenied();
                } else value(0);
                whitespace();
                if (offset == input.length()) return;
                expect(','); whitespace();
            }
        }
        private void value(int depth) {
            if (depth > 16) throw configDenied();
            whitespace();
            if (offset == input.length()) throw configDenied();
            char token = input.charAt(offset);
            if (token == '\'' || token == '"') { string(); return; }
            if (token == '[' || token == '{') {
                offset++; char end = token == '[' ? ']' : '}'; whitespace();
                while (offset < input.length() && input.charAt(offset) != end) {
                    if (token == '{') { string(); expect(':'); }
                    value(depth + 1); whitespace();
                    if (offset < input.length() && input.charAt(offset) == end) break;
                    expect(','); whitespace();
                }
                expect(end); return;
            }
            int start = offset;
            if (token == '-') offset++;
            while (offset < input.length() && (Character.isDigit(input.charAt(offset)) || input.charAt(offset) == '.')) offset++;
            if (offset > start) {
                if (!input.substring(start, offset).matches("-?[0-9]+(?:\\.[0-9]+)?")) throw configDenied();
                return;
            }
            if (!Set.of("true", "false", "none").contains(word().toLowerCase(Locale.ROOT))) throw configDenied();
        }
        private void string() {
            whitespace();
            if (offset >= input.length() || (input.charAt(offset) != '\'' && input.charAt(offset) != '"')) throw configDenied();
            char quote = input.charAt(offset++);
            while (offset < input.length()) {
                char next = input.charAt(offset++);
                if (next == quote) return;
                if (next == '\\') { if (offset == input.length()) throw configDenied(); offset++; }
                // dbt re-renders Jinja embedded inside configuration strings.
                if (next == '{' && offset < input.length() && "{%#".indexOf(input.charAt(offset)) >= 0) throw configDenied();
            }
            throw configDenied();
        }
        private String word() {
            whitespace(); int start = offset;
            while (offset < input.length() && (Character.isLetterOrDigit(input.charAt(offset)) || input.charAt(offset) == '_')) offset++;
            if (offset == start) throw configDenied();
            return input.substring(start, offset);
        }
        private void expect(char value) { whitespace(); if (offset == input.length() || input.charAt(offset++) != value) throw configDenied(); }
        private void whitespace() { while (offset < input.length() && Character.isWhitespace(input.charAt(offset))) offset++; }
    }
    public static void requireArtifacts(java.util.List<com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry> entries,
        java.util.List<ModelMaterializationSourceAvailabilityGuard.PinnedSourceDefinition> sources) {
        requireArtifacts(entries, sources, List.of());
    }

    /**
     * Verifies candidate SQL read sets while also admitting server-rendered read-only ODS ephemeral bridge targets
     * and any explicitly resolved physical ODS tables (F3/S16/T02).
     */
    public static void requireArtifacts(
        java.util.List<com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry> entries,
        java.util.List<ModelMaterializationSourceAvailabilityGuard.PinnedSourceDefinition> sources,
        Collection<String> allowedPhysicalOdsTables
    ) {
        Set<String> references = new LinkedHashSet<>();
        if (sources != null) {
            sources.forEach(source -> references.add(source.schemaName() + "." + source.tableName()));
        }
        if (allowedPhysicalOdsTables != null) {
            allowedPhysicalOdsTables.stream().filter(Objects::nonNull).forEach(references::add);
        }
        ModelingSafeMacroLibrary macros = macroLibrary(entries);
        for (var artifact : sqlArtifacts(entries)) {
            if (isMacro(artifact)) continue;
            String verifiedBridgeTarget = OdsPhysicalReferenceBridge.extractVerifiedPhysicalTarget(artifact.path(), artifact.content());
            if (verifiedBridgeTarget != null) {
                references.add(verifiedBridgeTarget);
                continue;
            }
            requireDeclared(artifact.content(), references, macros, artifact.path(), true);
        }
    }

    /** One model's first text problem found by {@link #syntaxProblems}. */
    public record SyntaxProblem(UUID modelSpecId, String message) {}

    /**
     * Build-check preview: the per-file checks of {@link #requireArtifacts} that depend only on the SQL text
     * (functions, casts, syntax, config literals). Undeclared tables, unresolved Jinja and macro-library problems
     * depend on the exact source pins and artifact set fixed at dispatch, so they are left to the dispatch check;
     * this method never reports a problem the dispatch check would not.
     */
    public static List<SyntaxProblem> syntaxProblems(List<com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry> entries) {
        ModelingSafeMacroLibrary macros;
        try {
            macros = macroLibrary(entries);
        } catch (ModelSpecException failure) {
            if (!CODE.equals(failure.code())) throw failure;
            return List.of();
        }
        List<SyntaxProblem> problems = new ArrayList<>();
        for (var entry : entries) {
            for (var artifact : sqlArtifacts(List.of(entry))) {
                if (isMacro(artifact)) continue;
                try {
                    requireDeclared(artifact.content(), List.of(), macros, artifact.path(), false);
                } catch (ModelSpecException failure) {
                    if (!CODE.equals(failure.code())) throw failure;
                    Object reason = failure.details() instanceof Map<?, ?> details ? details.get("reason") : null;
                    if (UNRESOLVED_JINJA.equals(reason)) continue;
                    problems.add(new SyntaxProblem(entry.modelSpecId(), failure.getMessage()));
                    break;
                }
            }
        }
        return List.copyOf(problems);
    }

    private static List<com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact> sqlArtifacts(
        List<com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry> entries) {
        return entries.stream().flatMap(entry -> entry.artifacts().stream())
            .filter(artifact -> artifact.path().toLowerCase(Locale.ROOT).endsWith(".sql"))
            .filter(artifact -> !RuntimeProvidedDbtMacros.contains(artifact.path(), artifact.content())).toList();
    }

    static ModelingSafeMacroLibrary macroLibrary(
        List<com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry> entries) {
        // Several models may carry the same macro file; identical copies count once, diverging copies are ambiguous.
        Map<String, String> macroFiles = new LinkedHashMap<>();
        for (var artifact : sqlArtifacts(entries)) {
            if (!isMacro(artifact)) continue;
            String previous = macroFiles.putIfAbsent(artifact.path().replace('\\', '/').toLowerCase(Locale.ROOT), Objects.toString(artifact.content(), ""));
            if (previous != null && !previous.equals(Objects.toString(artifact.content(), ""))) {
                throw denied("宏文件 " + artifact.path() + " 在不同模型中的内容不一致");
            }
        }
        ModelingSafeMacroLibrary macros = ModelingSafeMacroLibrary.parse(macroFiles.values());
        if (macros == null) throw denied("宏文件不能按安全宏解析（只支持由参数和允许函数组成的纯表达式宏）");
        return macros;
    }
    private static boolean isMacro(com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact artifact) {
        return artifact.path().replace('\\', '/').toLowerCase(Locale.ROOT).startsWith("macros/");
    }
    private static String normalize(String ref) { String value = ref.trim().replace("`", ""); return value.contains("\"") ? value.replace("\"", "") : value.toLowerCase(Locale.ROOT); }
    static final String CODE = "MODELING_SOURCE_READ_SET_UNVERIFIABLE";
    private static final String UNRESOLVED_JINJA = "含有无法静态核验的 Jinja 写法（{% %}、{# #} 或未登记的宏、变量）";
    /** Internal stand-ins for ref()/source(); they must not leak into messages (and keep preview checksums stable). */
    private static final Pattern PLACEHOLDER = Pattern.compile("f9_declared_[0-9a-f]{32}_[0-9]+");
    private static final String MESSAGE = "查询来源无法完整核验";
    private static ModelSpecException configDenied() {
        return denied("config(...) 的参数只能是字面量（字符串、数字、true/false、列表或字典）");
    }
    private static ModelSpecException denied(String reason) {
        return new ModelSpecException(CODE, MESSAGE + "：" + reason, ModelSpecException.Kind.UNPROCESSABLE, Map.of("reason", reason));
    }
    private static ModelSpecException located(ModelSpecException failure, String path) {
        if (path == null || path.isBlank()) return failure;
        Object reason = failure.details() instanceof Map<?, ?> details ? details.get("reason") : null;
        String text = reason == null ? failure.getMessage() : MESSAGE + "：" + reason;
        return new ModelSpecException(CODE, text + "（文件 " + path + "）", failure.kind(),
            Map.of("reason", Objects.toString(reason, failure.getMessage()), "path", path));
    }
}
