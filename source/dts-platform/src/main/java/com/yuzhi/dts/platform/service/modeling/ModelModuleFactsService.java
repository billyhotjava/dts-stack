package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository;
import com.yuzhi.dts.platform.service.modeling.ModelModuleFactsContract.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/** Query boundary: isolate unavailable projections without changing another module's facts or swallowing authorization failures. */
@Service
public class ModelModuleFactsService {
    private static final Logger LOG = LoggerFactory.getLogger(ModelModuleFactsService.class);
    private final ModelSpecApplicationService models;
    private final ModelModuleFactsRepository repository;

    public ModelModuleFactsService(ModelSpecApplicationService models, ModelModuleFactsRepository repository) {
        this.models = models;
        this.repository = repository;
    }

    public java.util.List<ScopeOption> scopes(String tenant, UUID modelId) {
        models.get(tenant, modelId);
        return repository.scopes(tenant, modelId);
    }

    // Deliberately no enclosing transaction: one failed PostgreSQL statement must not abort every independent projection.
    public View read(String tenant, UUID modelId, int revision, String checksum, String environment, String target,
        ModelRunPlanContract.DateRange range, UUID beforeRun, UUID beforeBinding, int limit) {
        if (revision < 1 || checksum == null || !checksum.matches("^[0-9a-f]{64}$")
            || environment == null || !environment.matches("^[A-Za-z0-9_-]{1,64}$")
            || target == null || target.isBlank() || target.length() > 256 || limit < 1 || limit > 100) {
            throw new ModelSpecException("MODEL_FACT_SCOPE_INVALID", "请明确模型修订、校验值、环境和执行目标；每页1至100条",
                ModelSpecException.Kind.BAD_REQUEST);
        }
        var model = models.revision(tenant, new ModelSpecContract.ModelRevisionRef(modelId, revision));
        if (!Objects.equals(checksum, model.checksum())) {
            throw new ModelSpecException("MODEL_FACT_VERSION_MISMATCH", "模型修订与校验值不匹配，请重新选择版本",
                ModelSpecException.Kind.CONFLICT);
        }
        Scope scope = new Scope(new ModelRef(modelId, revision, checksum), environment, target, range);
        Fact<Definition> definition = read("DEFINITION", () -> repository.definition(tenant, scope).orElse(null),
            "MODEL_DEFINITION_NOT_PUBLISHED");
        Fact<Implementation> implementation = read("IMPLEMENTATION", () -> repository.implementation(tenant, scope).orElse(null),
            "MODEL_IMPLEMENTATION_NOT_OBSERVED");
        Fact<Structure> structure = read("STRUCTURE", () -> repository.structure(tenant, scope).orElse(null),
            "MODEL_STRUCTURE_NOT_OBSERVED");
        if (structure.value() != null && (structure.value().physicalTarget() == null
            || structure.value().physicalTarget().objectId() == null)) {
            structure = new Fact<>(ReferenceStatus.UNKNOWN, structure.value(), "MODEL_PHYSICAL_IDENTITY_UNKNOWN", structure.observedAt());
        }
        Fact<JobPage> jobs = read("JOBS", () -> repository.jobs(tenant, scope, beforeBinding, limit), null);
        Fact<Run> committed = read("COMMITTED_RUN", () -> repository.lastCommittedRun(tenant, scope).orElse(null),
            "MODEL_DATA_NO_SUCCESS_RECORD");
        Fact<RunPage> runs = read("RUNS", () -> repository.runs(tenant, scope, beforeRun, limit), null);
        return new View(1, "MODELING", scope, definition, implementation, structure, jobs, committed, runs, Instant.now());
    }

    private <T> Fact<T> read(String field, Supplier<T> query, String noRecordCode) {
        try {
            T result = query.get();
            return new Fact<>(ReferenceStatus.KNOWN, result, result == null ? noRecordCode : null, Instant.now());
        } catch (DataAccessException failure) {
            LOG.warn("event=model_facts_query_unavailable field={} failureType={}", field, failure.getClass().getSimpleName());
            return new Fact<>(ReferenceStatus.UNAVAILABLE, null, "MODEL_FACT_" + field + "_UNAVAILABLE", Instant.now());
        }
    }
}
