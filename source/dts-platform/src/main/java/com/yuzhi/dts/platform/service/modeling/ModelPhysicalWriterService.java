package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.service.etl.DbtConfigService;
import java.net.URI;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Service;

@Service
public class ModelPhysicalWriterService {
    public static final String CONFLICT = "MODEL_PHYSICAL_TARGET_CONFLICT";
    public static final String RECOVERY = "该输出名已有维护方，请修改输出名，或将已有表作为只读来源。";
    private final JdbcTemplate jdbc;
    private final DbtConfigService config;
    private final InfraDataSourceRepository sources;
    private final OdsIngestionEvidenceClient ingestion;

    public ModelPhysicalWriterService(JdbcTemplate jdbc, DbtConfigService config, InfraDataSourceRepository sources,
        OdsIngestionEvidenceClient ingestion) {
        this.jdbc = jdbc;
        this.config = config;
        this.sources = sources;
        this.ingestion = ingestion;
    }

    private record Target(UUID source, String database, String schema) {}
    public record Owners(Set<UUID> models, boolean ingestionWriter) {
        public boolean occupiedByOther(UUID model) {
            return ingestionWriter || models.stream().anyMatch(owner -> !owner.equals(model));
        }
    }

    public Map<String, Owners> preview(List<String> names) {
        return names.isEmpty() ? Map.of() : owners(target(), names);
    }

    /** The upstream application transaction also owns the advisory lock and the subsequent implementation write. */
    public void prepare(UUID model, ModelLifecycleContract.SaveImplementationCommand command, String uniqueId) {
        if ("ephemeral".equals(command.materialization())) return;
        Target target = target();
        String name = ModelStructureBuildService.targetTable(model,command.inputs(),command.settings(),uniqueId);
        jdbc.queryForList("select set_config('dts.writer_source',?,true),set_config('dts.writer_database',?,true)," +
            "set_config('dts.writer_schema',?,true),pg_advisory_xact_lock(hashtextextended(?,1703))",
            target.source().toString(),target.database(),target.schema(),name);
        var occupied = owners(target,List.of(name)).get(name);
        if (occupied != null && occupied.occupiedByOther(model)) {
            throw new ModelReleaseCandidateException(CONFLICT,RECOVERY,ModelReleaseCandidateException.Kind.CONFLICT);
        }
    }

    private Map<String, Owners> owners(Target target,List<String> names) {
        var results = new HashMap<String,Owners>();
        jdbc.query("""
            select distinct identifier,model_spec_id from modeling_writer_inventory
             where identifier=any(?::text[]) and ((data_source_id,database_name,schema_name)=(?,?,?)
                 or num_nulls(data_source_id,database_name,schema_name)>0)
            """, row -> {
                results.computeIfAbsent(row.getString(1), ignored -> new Owners(new HashSet<>(),false))
                    .models().add(row.getObject(2,UUID.class));
            },new SqlArrayValue("text",names.toArray()),target.source(),target.database(),target.schema());
        for (var writer : ingestion.queryPhysicalTableWriters(target.source(),target.schema(),names)) {
            if (writer.sourceManaged() || writer.tasks()>0) results.put(writer.tableName(),new Owners(Set.of(),true));
        }
        return results;
    }

    private Target target() {
        var view = config.inspectModelBuildTarget();
        if (!view.ready()) throw unresolved(view.message());
        String database = view.database();
        if (database == null || database.isBlank()) {
            String url = sources.findById(view.dataSourceId()).map(s -> s.getJdbcUrl()).orElse("");
            if (!url.startsWith("jdbc:postgresql://")) throw unresolved("请核对目标数仓连接的数据库名称");
            String path = URI.create(url.substring(5)).getPath();
            if (path == null || path.length()<2) throw unresolved("请指定目标数仓数据库名称");
            database = path.substring(1);
        }
        return new Target(view.dataSourceId(),database.trim(),view.schema()==null || view.schema().isBlank() ? "public" : view.schema().trim());
    }

    private static ModelReleaseCandidateException unresolved(String message) {
        return new ModelReleaseCandidateException("MODEL_PHYSICAL_TARGET_UNRESOLVED", message,ModelReleaseCandidateException.Kind.UNPROCESSABLE);
    }
}
