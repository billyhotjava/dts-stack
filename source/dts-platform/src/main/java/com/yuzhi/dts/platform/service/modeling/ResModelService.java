package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.platform.service.catalog.ResModelDomainService;
import com.yuzhi.dts.platform.service.ingestion.ResModelBindingService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService.CreateResult;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.CreateModelSpecCommand;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.FieldRole;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.Grain;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ImplementationMode;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ImplementationPolicy;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.Layer;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.LoadStrategy;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelField;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelType;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanApplicationService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

@Service
public class ResModelService {

    public record Request(
        UUID planId,
        String departmentCode,
        UUID domainId,
        @NotBlank @Size(max = 200) String name,
        @NotNull UUID targetDataSourceId,
        @NotNull @Pattern(regexp = "[a-z][a-z0-9_]{0,62}[.][a-z][a-z0-9_]{0,62}") String targetTable,
        boolean createTable
    ) {}

    private static final List<Column> COLUMNS = columns();
    private final String tenant;
    private final WarehousePlanActorProvider actors;
    private final ModelingContextInitializationService contexts;
    private final WarehousePlanApplicationService plans;
    private final ResModelDomainService domains;
    private final ModelSpecApplicationService models;
    private final ResModelBindingService bindings;

    public ResModelService(
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant,
        WarehousePlanActorProvider actors,
        ModelingContextInitializationService contexts,
        WarehousePlanApplicationService plans,
        ResModelDomainService domains,
        ModelSpecApplicationService models,
        ResModelBindingService bindings
    ) {
        this.tenant = tenant;
        this.actors = actors;
        this.contexts = contexts;
        this.plans = plans;
        this.domains = domains;
        this.models = models;
        this.bindings = bindings;
    }

    public CreateResult create(Request request) {
        var actor = actors.currentActor();
        var scope = JsonNodeFactory.instance.objectNode();
        if (request.planId() != null) scope.put("planId", request.planId().toString());
        if (request.departmentCode() != null) scope.put("departmentCode", request.departmentCode());
        UUID source = request.targetDataSourceId();
        String table = request.targetTable();
        CreateResult result = contexts.withContext(tenant, actor, List.of(scope), resolved -> {
            UUID planId = UUID.fromString(resolved.getFirst().get("planId").asText());
            UUID domainId = request.domainId() == null ? domains.resolveDefault() : request.domainId();
            CreateResult saved = models.create(tenant, actor.ownerId(), command(request, planId, domainId));
            // A replay returns the original snapshot. A later edit must not silently rebind another target.
            ModelSpecView current = saved.replayed() ? models.get(tenant, saved.modelSpec().id()) : saved.modelSpec();
            if (!matches(current, source, table)) {
                throw new ModelSpecException("RES_MODEL_CHANGED", "源模型结构或目标表已变更，请核对模型后再试", ModelSpecException.Kind.CONFLICT);
            }
            bindings.prepare(source, table, request.createTable());
            return new CreateResult(current, saved.replayed());
        });

        // withContext has committed. A remote failure can now be retried using the same persisted model.
        ModelSpecView model = result.modelSpec();
        bindings.bind(source, table, model.planId(), plans.get(tenant, model.planId()).name(), model.id(), model.name());
        return result;
    }

    static CreateModelSpecCommand command(Request request, UUID planId, UUID domainId) {
        String table = request.targetTable();
        String target = "res-01://" + request.targetDataSourceId() + "/" + table;
        List<ModelField> fields = COLUMNS.stream().map(c -> new ModelField(
            c.name(), c.label(), c.type(), c.nullable(), target + "#" + c.name(), c.role(),
            SecurityLevelCatalog.DEFAULT_DATA_SECURITY_LEVEL.code(), null, false, null
        )).toList();
        return new CreateModelSpecCommand(
            planId, domainId, ModelType.SOURCE, Layer.ODS, request.name().strip(), "RES-01 海上风电仿真时序数据：" + table,
            ImplementationMode.DESIGNER_GENERATED, "table", null, null,
            new Grain("每个算例修订版本在每个采样时刻一条记录", List.of("revision_id", "time_s")), null, null,
            fields, List.of(), List.of(), List.of(), List.of(), List.of(), null, null, null,
            "res-01:" + UUID.nameUUIDFromBytes(target.getBytes(StandardCharsets.UTF_8)), null, null,
            new ImplementationPolicy(physicalName(table), LoadStrategy.INCREMENTAL, null, List.of()), "ODS"
        );
    }

    public static boolean matches(ModelSpecView model, UUID source, String table) {
        if (!ModelSpecContract.isCanonicalModel(model) || model.modelType() != ModelType.SOURCE || source == null || table == null ||
            model.implementationPolicy() == null || !physicalName(table).equals(model.implementationPolicy().physicalName()) ||
            model.fields().size() != COLUMNS.size()) return false;
        String prefix = "res-01://" + source + "/" + table + "#";
        for (int i = 0; i < COLUMNS.size(); i++) {
            Column c = COLUMNS.get(i);
            ModelField f = model.fields().get(i);
            if (!c.name().equals(f.name()) || !c.type().equals(f.dataType()) || !Boolean.valueOf(c.nullable()).equals(f.nullable()) ||
                !(prefix + c.name()).equals(f.sourceFieldRef())) return false;
        }
        return true;
    }

    private static String physicalName(String table) {
        return table.substring(table.indexOf('.') + 1);
    }

    private record Column(String name, String label, String type, boolean nullable, FieldRole role) {}

    private static List<Column> columns() {
        List<Column> columns = new ArrayList<>();
        columns.add(new Column("revision_id", "算例修订版本", "uuid", false, FieldRole.KEY));
        columns.add(new Column("time_s", "时间 (s)", "numeric", false, FieldRole.TIME));
        columns.add(new Column("source_line", "原文件行号", "integer", false, FieldRole.ATTRIBUTE));
        String dictionary;
        try {
            dictionary = new ClassPathResource("wind/res-01-dictionary.tsv").getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException error) {
            throw new UncheckedIOException("无法读取 RES-01 字段字典", error);
        }
        dictionary.lines().skip(1).map(line -> line.split("\t", -1))
            .filter(row -> "Y".equals(row[4]) && !"time_s".equals(row[3]))
            .forEach(row -> columns.add(new Column(row[3], row[5] + " " + row[2], "double precision", false, FieldRole.MEASURE)));
        columns.add(new Column("_dts_file_id", "文件编号", "varchar(64)", false, FieldRole.ATTRIBUTE));
        columns.add(new Column("_dts_file_sha256", "文件摘要", "char(64)", false, FieldRole.ATTRIBUTE));
        columns.add(new Column("_dts_task_id", "接入任务编号", "bigint", false, FieldRole.ATTRIBUTE));
        columns.add(new Column("_dts_execution_id", "执行编号", "bigint", false, FieldRole.ATTRIBUTE));
        columns.add(new Column("_dts_batch_id", "批次编号", "uuid", true, FieldRole.ATTRIBUTE));
        columns.add(new Column("_dts_ingested_at", "入库时间", "timestamptz", false, FieldRole.TIME));
        return List.copyOf(columns);
    }
}
