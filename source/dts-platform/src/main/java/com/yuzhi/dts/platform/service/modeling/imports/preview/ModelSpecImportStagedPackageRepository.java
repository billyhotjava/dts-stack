package com.yuzhi.dts.platform.service.modeling.imports.preview;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Storage of inspected packages staged for preview (S106 F4-T01). */
@Repository
public class ModelSpecImportStagedPackageRepository {

    private final JdbcTemplate jdbcTemplate;

    public ModelSpecImportStagedPackageRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional
    public void save(StagedPackage stagedPackage) {
        jdbcTemplate.update(
            """
            insert into modeling_model_spec_import_staged_package
                (id, tenant_id, actor_id, package_checksum, package_json, package_bytes, created_at, expires_at)
            values (?, ?, ?, ?, cast(? as jsonb), ?, ?, ?)
            """,
            stagedPackage.id(),
            stagedPackage.tenantId(),
            stagedPackage.actorId(),
            stagedPackage.packageChecksum(),
            stagedPackage.packageJson(),
            stagedPackage.packageBytes(),
            Timestamp.from(stagedPackage.createdAt()),
            Timestamp.from(stagedPackage.expiresAt())
        );
    }

    /** Only the inspecting actor of the same tenant can read an unexpired staged package. */
    public Optional<StagedPackage> findActive(UUID id, String tenantId, String actorId, Instant now) {
        return jdbcTemplate
            .query(
                """
                select id, tenant_id, actor_id, package_checksum, package_json::text as package_json,
                       package_bytes, created_at, expires_at
                  from modeling_model_spec_import_staged_package
                 where id = ? and tenant_id = ? and actor_id = ? and expires_at > ?
                """,
                (row, rowNumber) ->
                    new StagedPackage(
                        row.getObject("id", UUID.class),
                        row.getString("tenant_id"),
                        row.getString("actor_id"),
                        row.getString("package_checksum"),
                        row.getString("package_json"),
                        row.getLong("package_bytes"),
                        row.getTimestamp("created_at").toInstant(),
                        row.getTimestamp("expires_at").toInstant()
                    ),
                id,
                tenantId,
                actorId,
                Timestamp.from(now)
            )
            .stream()
            .findFirst();
    }

    /** Keeps the newest {@code keep} packages of an actor; older ones are superseded inspections. */
    @Transactional
    public int trimActorPackages(String tenantId, String actorId, int keep) {
        return jdbcTemplate.update(
            """
            delete from modeling_model_spec_import_staged_package
             where tenant_id = ? and actor_id = ?
               and id not in (
                   select id from modeling_model_spec_import_staged_package
                    where tenant_id = ? and actor_id = ?
                    order by created_at desc, id desc
                    limit ?
               )
            """,
            tenantId,
            actorId,
            tenantId,
            actorId,
            keep
        );
    }

    @Transactional
    public int deleteExpired(Instant now) {
        return jdbcTemplate.update(
            "delete from modeling_model_spec_import_staged_package where expires_at <= ?",
            Timestamp.from(now)
        );
    }

    /** CAS by actor, package id and expiry; one confirmed configuration is bounded by the existing staging row. */
    @Transactional
    public boolean saveConfiguration(UUID id, String tenantId, String actorId, String hash, String json, long bytes, Instant now) {
        return jdbcTemplate.update("""
            update modeling_model_spec_import_staged_package
               set configuration_json = cast(? as jsonb), configuration_hash = ?, configuration_bytes = ?,
                   configuration_confirmed_at = ?
             where id = ? and tenant_id = ? and actor_id = ? and expires_at > ?
            """, json, hash, bytes, Timestamp.from(now), id, tenantId, actorId, Timestamp.from(now)) == 1;
    }

    public Optional<String> findConfiguration(UUID id, String tenantId, String actorId, String hash, Instant now) {
        return jdbcTemplate.query("""
            select configuration_json::text
              from modeling_model_spec_import_staged_package
             where id = ? and tenant_id = ? and actor_id = ? and expires_at > ? and configuration_hash = ?
               and configuration_json is not null
            """, (row, index) -> row.getString(1), id, tenantId, actorId, Timestamp.from(now), hash).stream().findFirst();
    }

    public record StagedPackage(
        UUID id,
        String tenantId,
        String actorId,
        String packageChecksum,
        String packageJson,
        long packageBytes,
        Instant createdAt,
        Instant expiresAt
    ) {}
}
