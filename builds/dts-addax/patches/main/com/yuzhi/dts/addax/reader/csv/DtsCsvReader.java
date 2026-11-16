package com.yuzhi.dts.addax.reader.csv;

import com.wgzhao.addax.core.element.ColumnEntry;
import com.wgzhao.addax.core.element.LongColumn;
import com.wgzhao.addax.core.element.Record;
import com.wgzhao.addax.core.exception.AddaxException;
import com.wgzhao.addax.core.plugin.RecordSender;
import com.wgzhao.addax.core.spi.ErrorCode;
import com.wgzhao.addax.core.spi.Reader;
import com.wgzhao.addax.core.util.Configuration;
import com.wgzhao.addax.plugin.reader.txtfilereader.TxtFileReader;
import com.wgzhao.addax.storage.reader.StorageReaderUtil;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;

/** Managed CSV input: original logical record positions, followed by the existing Addax conversions. */
public final class DtsCsvReader extends Reader {
    public static class Job extends TxtFileReader.Job {}

    public static class Task extends Reader.Task {
        private Configuration config;
        private Path source;
        private List<ColumnEntry> columns;
        private int width;
        private long maxRecords, maxCells, maxCellChars, maxTextChars, maxBytes;

        @Override
        public void init() {
            config = getPluginJobConf();
            List<String> files = config.getList("sourceFiles", String.class);
            if (files == null || files.size() != 1) throw invalidConfig("Managed CSV requires exactly one source file");
            source = Path.of(files.get(0));
            if (!source.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".csv")) {
                throw invalidConfig("Managed CSV input must use the CSV file format");
            }
            if (!config.getBool("includeSourceRowNumber", false)
                || !"CSV_RECORD".equals(config.getString("sourceRowNumberKind"))
                || config.getInt("sourceRowNumberContractVersion", 0) != 1) {
                throw invalidConfig("Managed CSV source position contract is required");
            }
            if (!StandardCharsets.UTF_8.equals(Charset.forName(config.getString("encoding", "UTF-8")))) {
                throw invalidConfig("Managed CSV requires UTF-8 encoding");
            }
            if (config.getChar("fieldDelimiter", ',') != ',') throw invalidConfig("Managed CSV requires a comma delimiter");
            maxRecords = limit("maxRecords");
            maxCells = limit("maxCells");
            maxCellChars = limit("maxCellChars");
            maxTextChars = limit("maxTextChars");
            maxBytes = limit("maxBytes");
            long maxColumns = limit("maxColumns");
            width = config.getInt("sourceColumnCount", 0);
            columns = StorageReaderUtil.getListColumnEntry(config, "column");
            if (width < 1 || width > maxColumns || columns == null || columns.isEmpty() || columns.size() > maxColumns) {
                throw invalidConfig("Managed CSV source columns are outside the configured budget");
            }
            for (ColumnEntry column : columns) {
                Integer index = column.getIndex();
                if (index != null && (index < 0 || index >= width)) throw invalidConfig("CSV column index is outside the source schema");
            }
            if (config.getInt("skipRows", 0) < 0) throw invalidConfig("CSV skipRows must not be negative");
        }

        private long limit(String name) {
            long value = config.getLong("sourceLimits." + name, 0);
            if (value <= 0) throw invalidConfig("Managed CSV source limit is required: " + name);
            return value;
        }

        @Override
        public void startRead(RecordSender sender) {
            CSVFormat format = CSVFormat.DEFAULT.builder()
                .setDelimiter(config.getChar("fieldDelimiter", ','))
                .setNullString(config.getString("nullFormat"))
                .setIgnoreEmptyLines(false)
                .get();
            long skip = (config.getBool("skipHeader", true) ? 1L : 0L) + config.getInt("skipRows", 0);
            var converted = new ConversionReceiver();
            try {
                long bytes = Files.size(source);
                if (bytes <= 0 || bytes > maxBytes) throw invalidData("CSV input size is outside the configured budget");
                try (BufferedReader reader = Files.newBufferedReader(source, StandardCharsets.UTF_8)) {
                    reader.mark(1);
                    if (reader.read() != '\uFEFF') reader.reset();
                    try (CSVParser parser = CSVParser.parse(reader, format)) {
                        long cells = 0;
                        long text = 0;
                        for (CSVRecord record : parser) {
                            long position = record.getRecordNumber();
                            if (position > maxRecords) throw invalidData("CSV record count exceeds the configured budget");
                            if (record.size() > width) throw invalidData("CSV record " + position + " exceeds the source header width");
                            if (position > 1 && (cells += Math.max(width, columns.size())) > maxCells) {
                                throw invalidData("CSV normalized cell count exceeds the configured budget");
                            }
                            for (String value : record) {
                                if (value != null && (value.length() > maxCellChars || (text += value.length()) > maxTextChars)) {
                                    throw invalidData("CSV text exceeds the configured budget at record " + position);
                                }
                            }
                            if (position <= skip) continue;
                            String[] values = Arrays.copyOf(record.toList().toArray(new String[0]), width);
                            converted.record = sender.createRecord();
                            converted.complete = false;
                            StorageReaderUtil.transportOneRecord(converted, columns, values, config.getString("nullFormat"),
                                getTaskPluginCollector());
                            if (!converted.complete) throw invalidData("CSV record " + position + " could not be converted");
                            converted.record.addColumn(new LongColumn(position));
                            sender.sendToWriter(converted.record);
                        }
                    }
                }
            } catch (IOException failure) {
                throw AddaxException.asAddaxException(ErrorCode.IO_ERROR, "Managed CSV input could not be read", failure);
            }
        }

        @Override
        public void destroy() {}
    }

    // StorageReaderUtil catches conversion exceptions. Keep writer callbacks outside that boundary.
    private static final class ConversionReceiver implements RecordSender {
        private Record record;
        private boolean complete;
        @Override public Record createRecord() { return record; }
        @Override public void sendToWriter(Record record) { this.record = record; complete = true; }
        @Override public void flush() {}
        @Override public void terminate() {}
        @Override public void shutdown() {}
    }

    private static AddaxException invalidConfig(String message) {
        return AddaxException.asAddaxException(ErrorCode.CONFIG_ERROR, message);
    }
    private static AddaxException invalidData(String message) {
        return AddaxException.asAddaxException(ErrorCode.ILLEGAL_VALUE, message);
    }
}
