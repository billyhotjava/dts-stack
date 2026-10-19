package com.yuzhi.dts.platform.service.modeling.imports.converter;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits.Limit;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

/** Streams only artifact sections consumed by the existing converter; unused graphs/docs/stats never form a tree. */
final class SelectiveDbtArtifactReader {
    private static final Set<String> ROOT_FIELDS = Set.of("metadata", "nodes", "sources", "macros");
    // Includes every field consumed by conversion, convention rules, source parity and the safety budgets.
    // Configuration and meta remain intact because they are immutable package facts.
    private static final Set<String> NODE_FIELDS = Set.of(
        "resource_type", "unique_id", "package_name", "name", "description", "original_file_path", "path",
        "config", "meta", "depends_on", "tags", "columns", "raw_code", "raw_sql", "compiled_code", "compiled_sql", "macro_sql");
    private static final Set<String> CATALOG_NODE_FIELDS = Set.of("columns");
    private static final Set<String> MANIFEST_COLUMN_FIELDS = Set.of("name", "data_type", "description", "meta", "config", "tests");
    private static final Set<String> CATALOG_COLUMN_FIELDS = Set.of("name", "type", "index");
    private final ObjectMapper mapper;
    private final ModelImportLimits limits;
    private final int maxMacros;
    private long columns;

    private SelectiveDbtArtifactReader(ObjectMapper mapper, ModelImportLimits limits, int maxMacros) {
        this.mapper = mapper;
        this.limits = limits;
        this.maxMacros = maxMacros;
    }

    static JsonNode read(Path path, ObjectMapper mapper, ModelImportLimits limits, Limit sizeLimit, int maxMacros) throws IOException {
        var reader = new SelectiveDbtArtifactReader(mapper, limits, maxMacros);
        var factory = mapper.getFactory().copy();
        factory.setStreamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(128).maxStringLength(16 * 1024 * 1024).build());
        boolean catalog = path.getFileName().toString().equals("catalog.json");
        try (InputStream input = bounded(Files.newInputStream(path), limits.get(sizeLimit), sizeLimit, limits);
            JsonParser parser = factory.createParser(input)) {
            parser.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
            if (parser.nextToken() != JsonToken.START_OBJECT) throw invalid();
            ObjectNode root = mapper.createObjectNode();
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                if (parser.currentToken() != JsonToken.FIELD_NAME) throw invalid();
                String name = parser.currentName();
                JsonToken value = parser.nextToken();
                if (!ROOT_FIELDS.contains(name)) parser.skipChildren();
                else if (value == JsonToken.START_OBJECT && !"metadata".equals(name)) {
                    root.set(name, reader.nodes(parser, catalog, "macros".equals(name)));
                } else root.set(name, mapper.readTree(parser));
            }
            if (parser.nextToken() != null) throw invalid();
            return root;
        }
    }

    private ObjectNode nodes(JsonParser parser, boolean catalog, boolean macros) throws IOException {
        ObjectNode result = mapper.createObjectNode();
        int count = 0, maximum = macros ? maxMacros : limits.count(Limit.GRAPH_NODES);
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            if (parser.currentToken() != JsonToken.FIELD_NAME) throw invalid();
            String id = parser.currentName();
            if (++count > maximum) throw tooLarge(macros ? "dbt 宏节点超过 " + maximum : limits.exceeded(Limit.GRAPH_NODES, count));
            if (parser.nextToken() == JsonToken.START_OBJECT) result.set(id, node(parser, catalog));
            else result.set(id, mapper.readTree(parser));
        }
        return result;
    }

    private ObjectNode node(JsonParser parser, boolean catalog) throws IOException {
        ObjectNode node = mapper.createObjectNode();
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            if (parser.currentToken() != JsonToken.FIELD_NAME) throw invalid();
            String field = parser.currentName();
            JsonToken value = parser.nextToken();
            if (!(catalog ? CATALOG_NODE_FIELDS : NODE_FIELDS).contains(field)) parser.skipChildren();
            else if ("columns".equals(field) && value == JsonToken.START_OBJECT) node.set(field, columns(parser, catalog));
            else node.set(field, mapper.readTree(parser));
        }
        return node;
    }

    private ObjectNode columns(JsonParser parser, boolean catalog) throws IOException {
        ObjectNode result = mapper.createObjectNode();
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            if (parser.currentToken() != JsonToken.FIELD_NAME) throw invalid();
            String name = parser.currentName();
            if (++columns > limits.get(Limit.COLUMNS)) throw tooLarge(limits.exceeded(Limit.COLUMNS, columns));
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                result.set(name, mapper.readTree(parser));
                continue;
            }
            ObjectNode column = mapper.createObjectNode();
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                if (parser.currentToken() != JsonToken.FIELD_NAME) throw invalid();
                String field = parser.currentName();
                parser.nextToken();
                if ((catalog ? CATALOG_COLUMN_FIELDS : MANIFEST_COLUMN_FIELDS).contains(field)) column.set(field, mapper.readTree(parser));
                else parser.skipChildren();
            }
            result.set(name, column);
        }
        return result;
    }

    private static InputStream bounded(InputStream input, long maximum, Limit name, ModelImportLimits limits) {
        return new InputStream() {
            private long count;
            private void counted(int read) {
                if (read > 0 && (count += read) > maximum) throw tooLarge(limits.exceeded(name, count));
            }
            @Override public int read() throws IOException { int value = input.read(); counted(value < 0 ? 0 : 1); return value; }
            @Override public int read(byte[] buffer, int offset, int length) throws IOException {
                int read = input.read(buffer, offset, length); counted(read); return read;
            }
            @Override public void close() throws IOException { input.close(); }
        };
    }

    private static DbtModelArchiveInspectService.ArchiveInspectionException invalid() {
        return new DbtModelArchiveInspectService.ArchiveInspectionException("MODEL_IMPORT_ARCHIVE_INSPECTION_FAILED", "dbt 产物 JSON 格式无效");
    }
    private static DbtModelArchiveInspectService.ArchiveInspectionException tooLarge(String message) {
        return new DbtModelArchiveInspectService.ArchiveInspectionException("MODEL_IMPORT_ARCHIVE_TOO_COMPLEX", message);
    }
}
