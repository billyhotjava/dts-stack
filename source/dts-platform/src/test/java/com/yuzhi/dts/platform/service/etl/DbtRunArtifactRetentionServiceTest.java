package com.yuzhi.dts.platform.service.etl;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.nio.file.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

class DbtRunArtifactRetentionServiceTest {
    @TempDir Path workspace;
    private final Instant now = Instant.parse("2026-11-07T00:00:00Z");
    private final NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);

    private DbtRunArtifactRetentionService service() {
        DbtConfigService config = mock(DbtConfigService.class);
        when(config.resolveProjectDir()).thenReturn(workspace.toString());
        return new DbtRunArtifactRetentionService(config, jdbc, Duration.ofDays(7), Clock.fixed(now, ZoneOffset.UTC));
    }
    private Path evidence(UUID id) throws Exception {
        Path dir = workspace.resolve(".dts-run-artifacts").resolve(id.toString());
        Files.createDirectories(dir.resolve("target"));
        Files.writeString(dir.resolve("target/manifest.json"), "{}");
        return dir;
    }

    @Test
    void deletesOnlyLedgerApprovedExpiredRunsAndKeepsActiveUnknownAndRecentRuns() throws Exception {
        UUID expired = UUID.randomUUID();
        Path old = evidence(expired);
        Path active = evidence(UUID.randomUUID());
        Path unknown = evidence(UUID.randomUUID());
        Path recent = evidence(UUID.randomUUID());
        Path outside = Files.createDirectory(workspace.resolve("outside"));
        Files.writeString(outside.resolve("keep"), "keep");
        Files.createSymbolicLink(old.resolve("external"), outside);
        Path linked = workspace.resolve(".dts-run-artifacts").resolve(UUID.randomUUID().toString());
        Files.createSymbolicLink(linked, outside);
        Path unmanaged = Files.createDirectory(workspace.resolve(".dts-run-artifacts/not-a-run"));
        when(jdbc.query(anyString(), any(SqlParameterSource.class), org.mockito.ArgumentMatchers.<RowMapper<UUID>>any()))
            .thenReturn(List.of(expired));

        service().cleanupExpiredArtifacts();

        assertThat(old).doesNotExist();
        for (Path kept : List.of(active, unknown, recent, unmanaged, outside.resolve("keep"))) assertThat(kept).exists();
        assertThat(Files.isSymbolicLink(linked)).isTrue();
        var params = ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbc).query(anyString(), params.capture(), org.mockito.ArgumentMatchers.<RowMapper<UUID>>any());
        assertThat(params.getValue().getValue("cutoff")).isEqualTo(Timestamp.from(now.minus(Duration.ofDays(7))));
        assertThat((Collection<?>) params.getValue().getValue("groups")).hasSize(4);
    }

    @Test
    void ledgerUnavailableDoesNotDeleteAnyEvidence() throws Exception {
        Path keep = evidence(UUID.randomUUID());
        when(jdbc.query(anyString(), any(SqlParameterSource.class), org.mockito.ArgumentMatchers.<RowMapper<UUID>>any()))
            .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("unavailable"));
        assertThatThrownBy(() -> service().cleanupExpiredArtifacts())
            .isInstanceOf(org.springframework.dao.DataAccessResourceFailureException.class);
        assertThat(keep.resolve("target/manifest.json")).exists();
    }

    @Test
    void refusesSymbolicLinkRootAndDoesNotTouchItsTarget() throws Exception {
        Path outside = Files.createDirectory(workspace.resolve("outside"));
        Files.createSymbolicLink(workspace.resolve(".dts-run-artifacts"), outside);
        assertThatThrownBy(() -> service().cleanupExpiredArtifacts()).isInstanceOf(java.io.IOException.class);
        assertThat(outside).exists();
        verifyNoInteractions(jdbc);
    }

    @Test
    void absentArtifactRootNeedsNoDatabaseQuery() throws Exception {
        service().cleanupExpiredArtifacts();
        verifyNoInteractions(jdbc);
    }
}
