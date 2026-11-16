package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Read-only scalar queries in the isolated QA database; never production source data. */
@EnabledIfEnvironmentVariable(named = "DTS_F3_PG_URL", matches = ".+")
class ModelTimestampTextParserPostgresIT {
    @BeforeAll
    static void requireQaDatabase() {
        assertThat(System.getenv("DTS_F3_PG_URL")).contains("/f3_");
    }

    private static Connection connection() throws Exception {
        Connection connection = DriverManager.getConnection(System.getenv("DTS_F3_PG_URL"),
            System.getenv("DTS_F3_PG_USER"), System.getenv("DTS_F3_PG_PASSWORD"));
        connection.setReadOnly(true);
        return connection;
    }

    private static String parse(Connection connection, String format, String input) throws Exception {
        try (var query = connection.prepareStatement("select " + ModelTimestampTextParser.render("cast(? as text)", format))) {
            query.setString(1, input);
            query.setQueryTimeout(5);
            try (var result = query.executeQuery()) {
                assertThat(result.next()).isTrue();
                return result.getString(1);
            }
        }
    }

    @Test
    void parsesLocalTimesAndRejectsBadCalendarTimeFractionAndControlCharacters() throws Exception {
        try (var connection = connection()) {
            assertThat(parse(connection, "LOCAL_ISO", " 2024-02-29T23:59:59.123456 ")).isEqualTo("2024-02-29 23:59:59.123456");
            assertThat(parse(connection, "LOCAL_SLASH", "2026/11/16 10:30:00")).isEqualTo("2026-11-16 10:30:00");
            for (String value : new String[]{"2023-02-29 10:30:00", "2026-04-31 10:30:00", "0000-01-01 00:00:00",
                "2026-11-16 24:00:00", "2026-11-16 10:60:00", "2026-11-16 10:30:60",
                "2026-11-16 10:30:00.1234567", "2026-11-16 10:30:00Z", "2026-11-16 10:30:00\n",
                "2026-11-16\t10:30:00", "待确认", "", null}) {
                assertThat(parse(connection, "LOCAL_ISO", value)).as("input %s", value).isNull();
            }
        }
    }

    @Test
    void preservesExplicitOffsetsAndNormalizesTheUtcDesignator() throws Exception {
        try (var connection = connection()) {
            assertThat(parse(connection, "ISO_OFFSET", "2026-11-16T10:30:00Z")).isEqualTo("2026-11-16 10:30:00+00:00");
            assertThat(parse(connection, "ISO_OFFSET", "2026-11-16 10:30:00.123456+08:00"))
                .isEqualTo("2026-11-16 10:30:00.123456+08:00");
            for (String value : new String[]{"2026-11-16 10:30:00", "2026-11-16 10:30:00+14:01",
                "2026-11-16 10:30:00+15:00", "2026-11-16 10:30:00+08:60", "2026-11-16 10:30:00 UTC"}) {
                assertThat(parse(connection, "ISO_OFFSET", value)).isNull();
            }
            try (var query = connection.prepareStatement("select (" +
                ModelTimestampTextParser.render("cast(? as text)", "ISO_OFFSET") + ")::timestamptz at time zone 'UTC'")) {
                query.setString(1, "2026-11-16T10:30:00.123456+08:00");
                try (var rows = query.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getObject(1, LocalDateTime.class)).isEqualTo(LocalDateTime.of(2026, 11, 16, 2, 30, 0, 123456000));
                }
            }
        }
    }
}
