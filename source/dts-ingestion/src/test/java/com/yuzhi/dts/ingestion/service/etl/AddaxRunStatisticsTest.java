package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** S10DC-168: executor statistics come from the Addax log printed through Airflow. */
class AddaxRunStatisticsTest {

    /** Excerpt of the real run #1 log attached to S10DC-168 (14 rows read, 8 rejected). */
    static final String DIRTY_RUN_LOG = """
        [2026-10-15T11:24:39.023+0800] {docker.py:438} INFO - 2026-10-15 03:24:39.023 [  writer-0-0] WARN  CommonRdbmsWriter$Task - Rolling back the write, try to write one line at a time. because: Failed to convert the column {"byteSize":0,"rawData":"","type":"STRING"}to Date type.
        [2026-10-15T11:24:39.035+0800] {docker.py:438} INFO - 2026-10-15 03:24:39.034 [  writer-0-0] ERROR StdoutPluginCollector - The dirty data: {"exception":"Failed to convert the column {\\"byteSize\\":0,\\"rawData\\":\\"\\",\\"type\\":\\"STRING\\"}to Date type.","record":[{"byteSize":1,"rawData":"4","type":"STRING"},{"byteSize":4,"rawData":"p001","type":"STRING"},{"byteSize":0,"rawData":"","type":"STRING"},{"byteSize":4,"rawData":"设备到货","type":"STRING"},{"byteSize":10,"rawData":"2026-10-08","type":"STRING"},{"byteSize":0,"rawData":"","type":"STRING"}],"type":"writer"}
        [2026-10-15T11:24:39.036+0800] {docker.py:438} INFO - 2026-10-15 03:24:39.036 [  writer-0-0] ERROR StdoutPluginCollector - The dirty data: {"exception":"Failed to convert the column {\\"byteSize\\":0,\\"rawData\\":\\"\\",\\"type\\":\\"STRING\\"}to Date type.","record":[{"byteSize":1,"rawData":"5","type":"STRING"},{"byteSize":4,"rawData":"p001","type":"STRING"},{"byteSize":0,"rawData":"","type":"STRING"},{"byteSize":8,"rawData":"设备测试投入使用","type":"STRING"},{"byteSize":10,"rawData":"2026-10-12","type":"STRING"},{"byteSize":0,"rawData":"","type":"STRING"}],"type":"writer"}
        [2026-10-15T11:24:39.036+0800] {docker.py:438} INFO - 2026-10-15 03:24:39.036 [  writer-0-0] ERROR StdoutPluginCollector - The dirty data: {"exception":"Failed to convert the column {\\"byteSize\\":0,\\"rawData\\":\\"\\",\\"type\\":\\"STRING\\"}to Date type.","record":[{"byteSize":1,"rawData":"6","type":"STRING"},{"byteSize":4,"rawData":"p001","type":"STRING"},{"byteSize":0,"rawData":"","type":"STRING"},{"byteSize":4,"rawData":"设备验收","type":"STRING"},{"byteSize":10,"rawData":"2026-12-30","type":"STRING"},{"byteSize":0,"rawData":"","type":"STRING"}],"type":"writer"}
        [2026-10-15T11:24:39.037+0800] {docker.py:438} INFO - 2026-10-15 03:24:39.037 [  writer-0-0] ERROR StdoutPluginCollector - The dirty data: {"exception":"Failed to convert the column {\\"byteSize\\":0,\\"rawData\\":\\"\\",\\"type\\":\\"STRING\\"}to Date type.","record":[{"byteSize":1,"rawData":"7","type":"STRING"},{"byteSize":4,"rawData":"p001","type":"STRING"},{"byteSize":0,"rawData":"","type":"STRING"},{"byteSize":4,"rawData":"档案归档","type":"STRING"},{"byteSize":10,"rawData":"2027-01-10","type":"STRING"},{"byteSize":0,"rawData":"","type":"STRING"}],"type":"writer"}
        [2026-10-15T11:24:39.041+0800] {docker.py:438} INFO - 2026-10-15 03:24:39.041 [  writer-0-0] ERROR StdoutPluginCollector - The dirty data: {"exception":"Failed to convert the column {\\"byteSize\\":0,\\"rawData\\":\\"\\",\\"type\\":\\"STRING\\"}to Date type.","record":[{"byteSize":2,"rawData":"11","type":"STRING"},{"byteSize":4,"rawData":"p002","type":"STRING"},{"byteSize":0,"rawData":"","type":"STRING"},{"byteSize":4,"rawData":"设备到货","type":"STRING"},{"byteSize":10,"rawData":"2026-10-08","type":"STRING"},{"byteSize":0,"rawData":"","type":"STRING"}],"type":"writer"}
        [2026-10-15T11:24:39.042+0800] {docker.py:438} INFO - 2026-10-15 03:24:39.042 [  writer-0-0] ERROR StdoutPluginCollector - The dirty data: {"exception":"Failed to convert the column {\\"byteSize\\":0,\\"rawData\\":\\"\\",\\"type\\":\\"STRING\\"}to Date type.","record":[{"byteSize":2,"rawData":"12","type":"STRING"},{"byteSize":4,"rawData":"p002","type":"STRING"},{"byteSize":0,"rawData":"","type":"STRING"},{"byteSize":8,"rawData":"设备测试投入使用","type":"STRING"},{"byteSize":10,"rawData":"2026-10-12","type":"STRING"},{"byteSize":0,"rawData":"","type":"STRING"}],"type":"writer"}
        [2026-10-15T11:24:39.043+0800] {docker.py:438} INFO - 2026-10-15 03:24:39.042 [  writer-0-0] ERROR StdoutPluginCollector - The dirty data: {"exception":"Failed to convert the column {\\"byteSize\\":0,\\"rawData\\":\\"\\",\\"type\\":\\"STRING\\"}to Date type.","record":[{"byteSize":2,"rawData":"13","type":"STRING"},{"byteSize":4,"rawData":"p002","type":"STRING"},{"byteSize":0,"rawData":"","type":"STRING"},{"byteSize":4,"rawData":"设备验收","type":"STRING"},{"byteSize":10,"rawData":"2026-12-30","type":"STRING"},{"byteSize":0,"rawData":"","type":"STRING"}],"type":"writer"}
        [2026-10-15T11:24:39.043+0800] {docker.py:438} INFO - 2026-10-15 03:24:39.043 [  writer-0-0] ERROR StdoutPluginCollector - The dirty data: {"exception":"Failed to convert the column {\\"byteSize\\":0,\\"rawData\\":\\"\\",\\"type\\":\\"STRING\\"}to Date type.","record":[{"byteSize":2,"rawData":"14","type":"STRING"},{"byteSize":4,"rawData":"p002","type":"STRING"},{"byteSize":0,"rawData":"","type":"STRING"},{"byteSize":4,"rawData":"档案归档","type":"STRING"},{"byteSize":10,"rawData":"2027-01-10","type":"STRING"},{"byteSize":0,"rawData":"","type":"STRING"}],"type":"writer"}
        [2026-10-15T11:24:42.006+0800] {docker.py:438} INFO - 2026-10-15 03:24:42.006 [       job-0] INFO  StandAloneJobContainerCommunicator - Total 14 records, 339 bytes | Speed 113B/s, 4 records/s | Error 8 records, 164 bytes |  All Task WaitWriterTime 0.000s |  All Task WaitReaderTime 0.011s | Percentage 100.00%
        [2026-10-15T11:24:42.007+0800] {docker.py:438} INFO - Job start  at             : 2026-10-15 03:24:38
        [2026-10-15T11:24:42.007+0800] {docker.py:438} INFO - Job end    at             : 2026-10-15 03:24:42
        [2026-10-15T11:24:42.007+0800] {docker.py:438} INFO - Job took secs             :                  3s
        [2026-10-15T11:24:42.007+0800] {docker.py:438} INFO - Number of rec             :                  14
        [2026-10-15T11:24:42.007+0800] {docker.py:438} INFO - Failed record             :                   8
        """;

    static final String CLEAN_RUN_LOG = """
        [2026-10-15T12:00:01.000+0800] {docker.py:438} INFO - 2026-10-15 04:00:01.000 [       job-0] INFO  FileHelper           - Total source files to process: 1
        [2026-10-15T12:00:04.000+0800] {docker.py:438} INFO - 2026-10-15 04:00:04.000 [       job-0] INFO  StandAloneJobContainerCommunicator - Total 14 records, 339 bytes | Speed 113B/s, 4 records/s | Error 0 records, 0 bytes |  All Task WaitWriterTime 0.000s |  All Task WaitReaderTime 0.029s | Percentage 100.00%
        [2026-10-15T12:00:04.000+0800] {docker.py:438} INFO - Number of rec             :                  14
        [2026-10-15T12:00:04.000+0800] {docker.py:438} INFO - Failed record             :                   0
        """;

    @Test
    void runnerLogPrefixPreservesReadWriteAndErrorStatistics() {
        String prefixed = DIRTY_RUN_LOG.lines().map(line -> "addax | " + line).collect(java.util.stream.Collectors.joining("\n"));
        AddaxRunStatistics statistics = AddaxRunStatistics.parse(prefixed).orElseThrow();
        assertThat(statistics.totalRecords()).isEqualTo(14);
        assertThat(statistics.writtenRecords()).isEqualTo(6);
        assertThat(statistics.errorRecords()).isEqualTo(8);
    }

    @Test
    void parsesRejectedRecordsAndReasonsFromRealAddaxLog() {
        AddaxRunStatistics statistics = AddaxRunStatistics.parse(DIRTY_RUN_LOG).orElseThrow();

        assertThat(statistics.totalRecords()).isEqualTo(14L);
        assertThat(statistics.errorRecords()).isEqualTo(8L);
        assertThat(statistics.writtenRecords()).isEqualTo(6L);
        assertThat(statistics.hasRejectedRecords()).isTrue();
        assertThat(statistics.dirtySamples())
            .containsExactly("Failed to convert the column {\"byteSize\":0,\"rawData\":\"\",\"type\":\"STRING\"}to Date type.");
        assertThat(statistics.rejectedRecordsMessage())
            .contains("脏数据", "读取 14 行", "写入 6 行", "拒绝 8 行", "The dirty data", "to Date type");
    }

    @Test
    void parsesCleanRunAndIgnoresUnrelatedTotalLines() {
        AddaxRunStatistics statistics = AddaxRunStatistics.parse(CLEAN_RUN_LOG).orElseThrow();

        assertThat(statistics.totalRecords()).isEqualTo(14L);
        assertThat(statistics.errorRecords()).isZero();
        assertThat(statistics.writtenRecords()).isEqualTo(14L);
        assertThat(statistics.hasRejectedRecords()).isFalse();
        assertThat(statistics.dirtySamples()).isEmpty();
    }

    @Test
    void usesLastProgressReportWhenSummaryBlockIsMissing() {
        String log = """
            INFO  StandAloneJobContainerCommunicator - Total 5 records, 100 bytes | Speed 10B/s, 1 records/s | Error 1 records, 20 bytes | Percentage 40.00%
            INFO  StandAloneJobContainerCommunicator - Total 12 records, 300 bytes | Speed 30B/s, 3 records/s | Error 2 records, 40 bytes | Percentage 100.00%
            """;

        AddaxRunStatistics statistics = AddaxRunStatistics.parse(log).orElseThrow();

        assertThat(statistics.totalRecords()).isEqualTo(12L);
        assertThat(statistics.errorRecords()).isEqualTo(2L);
    }

    @Test
    void returnsEmptyWhenTheLogHasNoAddaxStatistics() {
        assertThat(AddaxRunStatistics.parse(null)).isEmpty();
        assertThat(AddaxRunStatistics.parse("")).isEmpty();
        assertThat(AddaxRunStatistics.parse("INFO - Total source files to process: 1")).isEmpty();
    }

    @Test
    void combinesPerTableTasks() {
        AddaxRunStatistics combined = AddaxRunStatistics.combine(List.of(
            new AddaxRunStatistics(10, 0, List.of()),
            new AddaxRunStatistics(4, 3, List.of("reason-a", "reason-b")),
            new AddaxRunStatistics(1, 1, List.of("reason-b", "reason-c", "reason-d"))
        )).orElseThrow();

        assertThat(combined.totalRecords()).isEqualTo(15L);
        assertThat(combined.errorRecords()).isEqualTo(4L);
        assertThat(combined.writtenRecords()).isEqualTo(11L);
        assertThat(combined.dirtySamples()).containsExactly("reason-a", "reason-b", "reason-c");
        assertThat(AddaxRunStatistics.combine(List.of())).isEmpty();
    }

    @Test
    void pinpointsOffendingColumnWhenVarcharLimitExceeded() {
        String longText = "x".repeat(520);
        String log = """
            [2026-11-11T21:07:15.566+0800] {docker.py:438} INFO - addax | 2026-11-11 21:07:15.566 [ writer-0-0] ERROR StdoutPluginCollector - The dirty data: {"exception":"ERROR: value too long for type character varying(500)","record":[{"byteSize":11,"rawData":"XM-2026-C10","type":"STRING"},{"byteSize":5,"rawData":"试验分系统","type":"STRING"},{"byteSize":1020,"rawData":"%s","type":"STRING"}],"type":"writer"}
            [2026-11-11T21:07:16.000+0800] {docker.py:438} INFO - Number of rec             :                  10
            [2026-11-11T21:07:16.000+0800] {docker.py:438} INFO - Failed record             :                   1
            """.formatted(longText);

        AddaxRunStatistics stats = AddaxRunStatistics.parse(
            log,
            List.of("项目编号/project_no", "分系统/subsystem", "措施说明/measure_content")
        ).orElseThrow();

        assertThat(stats.rejectedRecordsMessage())
            .contains("定位列：第3列「措施说明/measure_content」（长度 520 > character varying(500)）");
    }
}
