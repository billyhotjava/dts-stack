package com.yuzhi.dts.platform.service.modeling;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Package macros that are pure SQL expression templates and can therefore be expanded before the read set is verified.
 *
 * <p>A macro qualifies only when its body is plain SQL text plus {@code {{ param }}} or
 * {@code {{ other_safe_macro(param or 'literal', ...) }}}. Any statement block, comment block, filter, attribute access
 * or dbt context call rejects the whole library, so expansion never hides a relation from the guard.
 *
 * <p>A model's scope carries whole macro files but only the macros it reaches, so a file can define a second macro whose
 * callee is outside the scope. Such a macro is incomplete: it is still checked for form, but calling it leaves its Jinja
 * unexpanded and the guard denies the model.
 */
final class ModelingSafeMacroLibrary {
    static final ModelingSafeMacroLibrary EMPTY = new ModelingSafeMacroLibrary(Map.of());
    private static final int MAX_DEPTH = 8;
    private static final int MAX_EXPANDED_CHARS = 2_000_000;
    private static final String NAME = "[A-Za-z_][A-Za-z0-9_]*";
    private static final Pattern DEFINITION = Pattern.compile("(?s)\\{%-?\\s*macro\\s+(" + NAME + ")\\s*\\(([^)]*)\\)\\s*-?%}(.*?)\\{%-?\\s*endmacro\\s*-?%}");
    private static final Pattern EXPRESSION = Pattern.compile("(?s)\\{\\{-?(.*?)-?}}");
    private static final Pattern CALL = Pattern.compile("(?s)\\s*(" + NAME + ")\\s*\\((.*)\\)\\s*");
    private static final Pattern VARIABLE = Pattern.compile("\\s*(" + NAME + ")\\s*");
    private static final Set<String> RESERVED = Set.of("ref", "source", "config", "var", "env_var", "this", "run_query", "adapter", "statement",
        "execute", "return", "log", "exceptions", "modules", "graph", "model", "target", "builtins", "caller", "dbt", "invocation_id",
        "is_incremental", "load_result", "fromjson", "tojson", "fromyaml", "toyaml", "zip", "set", "do", "call", "namespace");
    /**
     * dbt or the platform invokes these without a model call site (schema/alias resolution, adapter dispatch, runtime
     * hooks and run-operations), so a package macro with such a name would run outside the verified read set.
     */
    private static final Pattern IMPLICIT = Pattern.compile("generate_[a-z_]*_name|.*__.*|materialization_.*|test_.*|ensure_date_helpers|truncate_relation");
    private record Macro(String name, List<String> params, String body) {}
    private final Map<String, Macro> macros;

    private ModelingSafeMacroLibrary(Map<String, Macro> macros) { this.macros = Map.copyOf(macros); }

    /** Parses macro files; returns null when any file is not entirely made of safe expression macros. */
    static ModelingSafeMacroLibrary parse(Collection<String> files) {
        Map<String, Macro> macros = new HashMap<>();
        for (String file : files) {
            Matcher definitions = DEFINITION.matcher(Objects.toString(file, ""));
            int last = 0;
            while (definitions.find()) {
                if (!file.substring(last, definitions.start()).isBlank()) return null;
                String name = definitions.group(1);
                List<String> params = new ArrayList<>();
                for (String param : definitions.group(2).split(",")) {
                    if (param.isBlank() && definitions.group(2).isBlank()) break;
                    if (!param.trim().matches(NAME) || RESERVED.contains(param.trim())) return null;
                    params.add(param.trim());
                }
                if (RESERVED.contains(name) || IMPLICIT.matcher(name).matches() || macros.put(name, new Macro(name, List.copyOf(params), definitions.group(3))) != null) return null;
                last = definitions.end();
            }
            if (!file.substring(last).isBlank()) return null;
        }
        ModelingSafeMacroLibrary library = new ModelingSafeMacroLibrary(macros);
        Set<String> incomplete = library.incomplete();
        for (Macro macro : macros.values()) if (!library.bodyIsSafe(macro, incomplete)) return null;
        return library;
    }

    boolean isEmpty() { return macros.isEmpty(); }

    /** Expands calls to known macros; any other Jinja is left in place so the caller still rejects it. */
    String expand(String sql) {
        Matcher expressions = EXPRESSION.matcher(sql);
        StringBuilder result = new StringBuilder();
        while (expressions.find()) {
            String replacement = expressions.group();
            Matcher call = CALL.matcher(expressions.group(1));
            if (call.matches() && macros.containsKey(call.group(1))) {
                List<String> arguments = arguments(call.group(2), Map.of());
                if (arguments != null) replacement = render(macros.get(call.group(1)), arguments, 0);
                if (replacement == null) return sql;
            }
            expressions.appendReplacement(result, Matcher.quoteReplacement(replacement));
            if (result.length() > MAX_EXPANDED_CHARS) return sql;
        }
        expressions.appendTail(result);
        return result.toString();
    }

    private String render(Macro macro, List<String> arguments, int depth) {
        if (depth > MAX_DEPTH || arguments.size() != macro.params().size()) return null;
        Map<String, String> scope = new HashMap<>();
        for (int i = 0; i < arguments.size(); i++) scope.put(macro.params().get(i), arguments.get(i));
        Matcher expressions = EXPRESSION.matcher(macro.body());
        StringBuilder result = new StringBuilder();
        while (expressions.find()) {
            String value;
            Matcher variable = VARIABLE.matcher(expressions.group(1));
            Matcher call = CALL.matcher(expressions.group(1));
            if (variable.matches()) value = scope.get(variable.group(1));
            else if (call.matches() && macros.containsKey(call.group(1))) {
                List<String> nested = arguments(call.group(2), scope);
                value = nested == null ? null : render(macros.get(call.group(1)), nested, depth + 1);
            } else value = null;
            if (value == null) return null;
            expressions.appendReplacement(result, Matcher.quoteReplacement(value));
            if (result.length() > MAX_EXPANDED_CHARS) return null;
        }
        expressions.appendTail(result);
        return result.toString();
    }

    /** Macros whose expansion reaches a name this library does not define, directly or through another macro. */
    private Set<String> incomplete() {
        Set<String> result = new HashSet<>();
        for (boolean changed = true; changed; ) {
            changed = false;
            for (Macro macro : macros.values()) {
                if (result.contains(macro.name())) continue;
                Matcher expressions = EXPRESSION.matcher(macro.body());
                while (expressions.find()) {
                    Matcher call = CALL.matcher(expressions.group(1));
                    if (call.matches() && (!macros.containsKey(call.group(1)) || result.contains(call.group(1)))) {
                        changed = result.add(macro.name());
                        break;
                    }
                }
            }
        }
        return result;
    }

    private boolean bodyIsSafe(Macro macro, Set<String> incomplete) {
        String withoutExpressions = EXPRESSION.matcher(macro.body()).replaceAll("");
        if (withoutExpressions.contains("{{") || withoutExpressions.contains("}}") || withoutExpressions.contains("{%") || withoutExpressions.contains("{#")) return false;
        Map<String, String> probe = new HashMap<>();
        macro.params().forEach(param -> probe.put(param, param));
        Matcher expressions = EXPRESSION.matcher(macro.body());
        while (expressions.find()) {
            Matcher variable = VARIABLE.matcher(expressions.group(1));
            if (variable.matches()) { if (!probe.containsKey(variable.group(1))) return false; continue; }
            Matcher call = CALL.matcher(expressions.group(1));
            if (!call.matches() || arguments(call.group(2), probe) == null) return false;
            String callee = call.group(1);
            if (!macros.containsKey(callee) && (RESERVED.contains(callee) || IMPLICIT.matcher(callee).matches())) return false;
        }
        return incomplete.contains(macro.name()) || render(macro, macro.params(), 0) != null;
    }

    /** Arguments are string literals without Jinja, or names bound in the current macro scope. */
    private static List<String> arguments(String input, Map<String, String> scope) {
        List<String> values = new ArrayList<>();
        int offset = 0;
        while (true) {
            while (offset < input.length() && Character.isWhitespace(input.charAt(offset))) offset++;
            if (offset == input.length()) return values.isEmpty() ? values : null;
            char first = input.charAt(offset);
            if (first == '\'' || first == '"') {
                int end = input.indexOf(first, offset + 1);
                if (end < 0) return null;
                String literal = input.substring(offset + 1, end);
                if (literal.contains("\\") || literal.contains("{") || literal.contains("}")) return null;
                values.add(literal);
                offset = end + 1;
            } else {
                int start = offset;
                while (offset < input.length() && (Character.isLetterOrDigit(input.charAt(offset)) || input.charAt(offset) == '_')) offset++;
                String name = input.substring(start, offset);
                if (name.isEmpty() || !scope.containsKey(name)) return null;
                values.add(scope.get(name));
            }
            while (offset < input.length() && Character.isWhitespace(input.charAt(offset))) offset++;
            if (offset == input.length()) return values;
            if (input.charAt(offset++) != ',') return null;
        }
    }
}
