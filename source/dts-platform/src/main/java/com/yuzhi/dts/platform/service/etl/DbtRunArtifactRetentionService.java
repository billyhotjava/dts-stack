package com.yuzhi.dts.platform.service.etl;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Removes expired file evidence only after the existing dispatch ledger is terminal. */
@Service
public class DbtRunArtifactRetentionService {
    private static final Logger LOG = LoggerFactory.getLogger(DbtRunArtifactRetentionService.class);
    private static final int QUERY_BATCH_SIZE = 500;
    private final DbtConfigService config;
    private final NamedParameterJdbcTemplate jdbc;
    private final Duration retention;
    private final Clock clock;

    @Autowired
    public DbtRunArtifactRetentionService(DbtConfigService config, JdbcTemplate jdbc,
        @Value("${dts.dbt.run-artifacts-retention-hours:168}") long retentionHours) {
        this(config, new NamedParameterJdbcTemplate(jdbc), Duration.ofHours(retentionHours), Clock.systemUTC());
    }

    DbtRunArtifactRetentionService(DbtConfigService config, NamedParameterJdbcTemplate jdbc,
        Duration retention, Clock clock) {
        if (retention.isNegative() || retention.isZero()) throw new IllegalArgumentException("Artifact retention must be positive");
        this.config = config;
        this.jdbc = jdbc;
        this.retention = retention;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${dts.dbt.run-artifacts-cleanup-delay-ms:3600000}",
        initialDelayString = "${dts.dbt.run-artifacts-cleanup-initial-delay-ms:60000}")
    public void cleanupExpiredArtifacts() throws IOException {
        String workspace = config.resolveProjectDir();
        if (workspace == null || workspace.isBlank()) return;
        Path root = Path.of(workspace).resolve(".dts-run-artifacts");
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return;
        if (Files.isSymbolicLink(root) || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Run artifact root must be a directory, not a symbolic link");
        }
        List<UUID> groups = new ArrayList<>();
        try (var directories = Files.list(root)) {
            directories.filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)).forEach(path -> {
                String name = path.getFileName().toString();
                if (name.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
                    groups.add(UUID.fromString(name));
                }
            });
        }
        Timestamp cutoff = Timestamp.from(clock.instant().minus(retention));
        int removed = 0;
        for (int start = 0; start < groups.size(); start += QUERY_BATCH_SIZE) {
            List<UUID> batch = groups.subList(start, Math.min(start + QUERY_BATCH_SIZE, groups.size()));
            List<UUID> expired = jdbc.query("""
                select id from modeling_materialization_dispatch
                 where id in (:groups) and status in ('COMPLETED', 'FAILED') and last_modified_at < :cutoff
                union all
                select id from modeling_operational_run_dispatch
                 where id in (:groups) and status in ('COMPLETED', 'FAILED') and last_modified_at < :cutoff
                """, new MapSqlParameterSource("groups", batch).addValue("cutoff", cutoff),
                (row, index) -> row.getObject("id", UUID.class));
            for (UUID group : expired) {
                Path directory = root.resolve(group.toString());
                if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) continue;
                try (var files = Files.walk(directory)) {
                    for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
                }
                removed++;
            }
        }
        if (removed > 0) LOG.info("event=dbt_run_artifacts_expired removed={} retention_hours={}", removed, retention.toHours());
    }
}
