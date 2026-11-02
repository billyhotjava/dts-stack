package com.yuzhi.dts.platform.repository.modeling;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Per-model lookups for the release progress view: which candidate and which structure build each model is in. */
@Repository
public class ModelReleaseProgressRepository {

    /** A model's open candidate first, then its published one, then the latest closed one. */
    private static final String DATA_PRIORITY =
        "case when c.status not in ('PUBLISHED','REJECTED','ROLLED_BACK','CANCELLED','STALE','STRUCTURE_READY','STRUCTURE_FAILED')" +
        " then 0 when c.status = 'PUBLISHED' then 1 else 2 end";

    public record StructureBuild(UUID candidateId, String status) {}

    private final JdbcTemplate jdbc;

    public ModelReleaseProgressRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<UUID, UUID> latestDataCandidates(String tenantId, UUID planId, String environment, List<UUID> modelIds) {
        Map<UUID, UUID> result = new LinkedHashMap<>();
        if (modelIds.isEmpty()) return result;
        jdbc.query(
            "select distinct on (e.model_spec_id) e.model_spec_id, c.id from modeling_model_release_candidate c" +
            " join modeling_model_release_candidate_entry e on e.candidate_id = c.id" +
            " where c.tenant_id = ? and c.plan_id = ? and c.environment = ? and c.origin not in ('SCHEMA_ONLY_INTENT', 'STRUCTURE_BUILD')" +
            " and e.model_spec_id in (" + placeholders(modelIds) + ")" +
            " order by e.model_spec_id, " + DATA_PRIORITY + ", c.last_modified_date desc, c.id",
            row -> {
                result.put(row.getObject(1, UUID.class), row.getObject(2, UUID.class));
            },
            arguments(tenantId, planId, environment, modelIds)
        );
        return result;
    }

    public Map<UUID, StructureBuild> latestStructureBuilds(String tenantId, UUID planId, String environment, List<UUID> modelIds) {
        Map<UUID, StructureBuild> result = new LinkedHashMap<>();
        if (modelIds.isEmpty()) return result;
        jdbc.query(
            "select distinct on (e.model_spec_id) e.model_spec_id, c.id, c.status from modeling_model_release_candidate c" +
            " join modeling_model_release_candidate_entry e on e.candidate_id = c.id and e.tenant_id = c.tenant_id and e.plan_id = c.plan_id" +
            " join modeling_model_spec s on s.id = e.model_spec_id and s.tenant_id = e.tenant_id and s.plan_id = e.plan_id" +
            " and e.revision = s.revision and e.checksum = s.current_checksum" +
            " where c.tenant_id = ? and c.plan_id = ? and c.environment = ? and c.origin = 'STRUCTURE_BUILD'" +
            " and e.model_spec_id in (" + placeholders(modelIds) + ")" +
            " order by e.model_spec_id, c.last_modified_date desc, c.id",
            row -> {
                result.put(row.getObject(1, UUID.class), new StructureBuild(row.getObject(2, UUID.class), row.getString(3)));
            },
            arguments(tenantId, planId, environment, modelIds)
        );
        return result;
    }

    private static String placeholders(List<UUID> ids) {
        return String.join(",", Collections.nCopies(ids.size(), "?"));
    }

    private static Object[] arguments(String tenantId, UUID planId, String environment, List<UUID> ids) {
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(planId);
        args.add(environment);
        args.addAll(ids);
        return args.toArray();
    }
}
