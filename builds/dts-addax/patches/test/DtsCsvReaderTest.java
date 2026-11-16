package com.yuzhi.dts.addax.patch;

import com.yuzhi.dts.addax.reader.csv.DtsCsvReader;
import com.wgzhao.addax.core.element.Record;
import com.wgzhao.addax.core.exception.AddaxException;
import com.wgzhao.addax.core.plugin.RecordSender;
import com.wgzhao.addax.core.transport.record.DefaultRecord;
import com.wgzhao.addax.core.util.Configuration;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class DtsCsvReaderTest {
    private DtsCsvReaderTest() {}

    public static void main(String[] args) throws Exception {
        keepsLogicalPositionsAcrossQuotedNewlinesAndEmptyRecords();
        keepsOriginalPositionsWhenSkippingRecords();
        keepsTheHeaderPositionWhenHeaderIsNotSkipped();
        readsBomQuotedHeadersAndEmptyFinalQuotedRecords();
        rejectsExtraFieldsInsteadOfSilentlySkippingARecord();
        enforcesFrozenLimitsBeforePaddingOrWritingRecords();
        closesInputAndPreservesWriterFailure();
        inheritedJobSplittingPreservesTheManagedContract();
        System.out.println("DtsCsvReaderTest: all 8 groups passed");
    }

    private static void keepsLogicalPositionsAcrossQuotedNewlinesAndEmptyRecords() throws Exception {
        Path file = csv("id,amount\r\n\"first\nrecord\", 0007 \r\n\r\nsame,2\r\nsame,2");
        try {
            List<Record> rows = read(config(file), null);
            equal(4, rows.size(), "all CSV records, including the empty record");
            equal("first\nrecord", rows.get(0).getColumn(0).asString(), "quoted newline");
            equal(" 0007 ", rows.get(0).getColumn(1).asString(), "untrimmed text");
            equal(null, rows.get(1).getColumn(0).getRawData(), "empty record value");
            equal(null, rows.get(1).getColumn(1).getRawData(), "missing field padded to NULL");
            for (int i = 0; i < rows.size(); i++) {
                equal(3, rows.get(i).getColumnNumber(), "business fields plus source position");
                equal(i + 2L, rows.get(i).getColumn(2).asLong(), "original logical position");
            }
        } finally { Files.deleteIfExists(file); }
    }

    private static void keepsOriginalPositionsWhenSkippingRecords() throws Exception {
        Path file = csv("id,amount\nfirst,1\n\nlast,2\n");
        try {
            var config = config(file);
            config.set("skipRows", 2);
            List<Record> rows = read(config, null);
            equal(1, rows.size(), "two skipped source records");
            equal(4L, rows.get(0).getColumn(2).asLong(), "position after skipped records");
        } finally { Files.deleteIfExists(file); }
    }

    private static void keepsTheHeaderPositionWhenHeaderIsNotSkipped() throws Exception {
        Path file = csv("id,amount\nvalue,1\n");
        try {
            var config = config(file);
            config.set("skipHeader", false);
            equal(1L, read(config, null).get(0).getColumn(2).asLong(), "header is source record one");
        } finally { Files.deleteIfExists(file); }
    }

    private static void readsBomQuotedHeadersAndEmptyFinalQuotedRecords() throws Exception {
        Path file = csv("\uFEFF\"id,label\",amount\n\"\"");
        try {
            var rows = read(config(file), null);
            equal(1, rows.size(), "empty quoted record at EOF");
            equal(2L, rows.get(0).getColumn(2).asLong(), "record position with BOM");
            equal(null, rows.get(0).getColumn(0).getRawData(), "empty field follows nullFormat");
        } finally { Files.deleteIfExists(file); }
    }

    private static void rejectsExtraFieldsInsteadOfSilentlySkippingARecord() throws Exception {
        Path file = csv("id,amount\nvalue,1,extra\n");
        try {
            try {
                read(config(file), null);
                throw new AssertionError("extra source fields must fail");
            } catch (AddaxException expected) {
                contains(expected.getMessage(), "record 2", "bad source record");
                if (expected.getMessage().contains("value,1,extra")) throw new AssertionError("error leaked the original row");
            }
            noDescriptor(file);
        } finally { Files.deleteIfExists(file); }
    }

    private static void enforcesFrozenLimitsBeforePaddingOrWritingRecords() throws Exception {
        Path file = csv("id,amount\na\nb\nc\n");
        try {
            var config = config(file);
            config.set("sourceLimits.maxCells", 4);
            try {
                read(config, null);
                throw new AssertionError("padding must consume the cell budget");
            } catch (AddaxException expected) { contains(expected.getMessage(), "cell count", "normalized cells"); }
            config = config(file);
            config.set("sourceLimits.maxRecords", 2);
            try {
                read(config, null);
                throw new AssertionError("record limit must fail");
            } catch (AddaxException expected) { contains(expected.getMessage(), "record count", "record budget"); }
            noDescriptor(file);
        } finally { Files.deleteIfExists(file); }
    }

    private static void closesInputAndPreservesWriterFailure() throws Exception {
        Path file = csv("id,amount\nvalue,1\n");
        try {
            var failure = new IllegalStateException("writer refused the record");
            try {
                read(config(file), failure);
                throw new AssertionError("writer failure must propagate");
            } catch (RuntimeException actual) { equal(failure, actual, "original failure"); }
            noDescriptor(file);
        } finally { Files.deleteIfExists(file); }
    }

    private static void inheritedJobSplittingPreservesTheManagedContract() throws Exception {
        Path file = csv("id,amount\nvalue,1\n");
        try {
            var config = config(file);
            config.set("path", List.of(file.toString()));
            var job = new DtsCsvReader.Job();
            job.setPluginJobConf(config);
            job.init();
            job.prepare();
            var parts = job.split(2);
            equal(1, parts.size(), "one managed source file");
            equal("CSV_RECORD", parts.get(0).getString("sourceRowNumberKind"), "split contract");
            equal(2L, read(parts.get(0), null).get(0).getColumn(2).asLong(), "split task position");
        } finally { Files.deleteIfExists(file); }
    }

    private static Configuration config(Path file) {
        Map<String, Object> config = new HashMap<>();
        config.put("sourceFiles", List.of(file.toString()));
        config.put("sourceColumnCount", 2);
        config.put("includeSourceRowNumber", true);
        config.put("sourceRowNumberKind", "CSV_RECORD");
        config.put("sourceRowNumberContractVersion", 1);
        config.put("encoding", "UTF-8");
        config.put("fieldDelimiter", ",");
        config.put("nullFormat", "");
        config.put("skipHeader", true);
        config.put("column", List.of(Map.of("index", 0, "type", "string"), Map.of("index", 1, "type", "string")));
        config.put("sourceLimits", Map.of("maxRecords", 100001, "maxColumns", 1024, "maxCells", 2000000,
            "maxCellChars", 32767, "maxTextChars", 32000000, "maxBytes", 50L * 1024 * 1024));
        return Configuration.from(config);
    }

    private static List<Record> read(Configuration config, RuntimeException failure) {
        var task = new DtsCsvReader.Task();
        task.setPluginJobConf(config);
        task.init();
        List<Record> rows = new ArrayList<>();
        task.startRead(new RecordSender() {
            @Override public Record createRecord() { return new DefaultRecord(); }
            @Override public void sendToWriter(Record record) { if (failure != null) throw failure; rows.add(record); }
            @Override public void flush() {}
            @Override public void terminate() {}
            @Override public void shutdown() {}
        });
        return rows;
    }

    private static Path csv(String content) throws Exception {
        Path file = Files.createTempFile("dts-csv-position-", ".csv");
        Files.writeString(file, content);
        return file;
    }

    private static void noDescriptor(Path file) throws Exception {
        String path = file.toRealPath().toString();
        try (var descriptors = Files.list(Path.of("/proc/self/fd"))) {
            for (Path descriptor : descriptors.toList()) {
                if (descriptor.toFile().getCanonicalPath().equals(path)) throw new AssertionError("CSV descriptor leaked");
            }
        }
    }
    private static void equal(Object expected, Object actual, String message) {
        if (!java.util.Objects.equals(expected, actual)) throw new AssertionError(message + ": expected " + expected + ", got " + actual);
    }
    private static void contains(String actual, String expected, String message) {
        if (actual == null || !actual.contains(expected)) throw new AssertionError(message + ": " + actual);
    }
}
