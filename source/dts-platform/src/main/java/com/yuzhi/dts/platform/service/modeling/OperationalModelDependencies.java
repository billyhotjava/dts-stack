package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationSourceSnapshotRepository;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Reads already computed upstreams without adding them to the task's execution selectors. */
@Service
public class OperationalModelDependencies {
    private final ModelMaterializationSourceSnapshotRepository snapshots;
    private final ModelingSourceScopeGuard access;
    private final ModelMaterializationProperties properties;

    public OperationalModelDependencies(ModelMaterializationSourceSnapshotRepository snapshots,
        ModelingSourceScopeGuard access, ModelMaterializationProperties properties) {
        this.snapshots = snapshots;
        this.access = access;
        this.properties = properties;
    }

    public List<CandidateArtifact> resolve(UUID groupId, String tenant, UUID planId, List<Pin> requested) {
        if (requested.isEmpty()) return List.of();
        Map<UUID, Pin> unique = new LinkedHashMap<>();
        for (Pin pin : requested) {
            Pin previous = unique.putIfAbsent(pin.modelSpecId(), pin);
            if (previous != null && !previous.equals(pin)) throw unavailable("上游模型包含冲突的固定版本");
        }
        if (unique.size() > 100) throw unavailable("一次运行最多引用100个外部模型");
        List<UUID> ids = unique.keySet().stream().sorted().toList();
        access.requireModels(tenant, planId, ids);
        List<Relation> observed = snapshots.findOperationalDependencyRelations(groupId, ids);
        if (observed.size() != unique.size()) throw unavailable("上游模型缺少当前环境的物理计算结果");
        Map<String, UUID> selectors = new LinkedHashMap<>();
        List<CandidateArtifact> artifacts = new ArrayList<>();
        for (Relation relation : observed) {
            Pin pin = unique.remove(relation.pin().modelSpecId());
            if (pin == null || !pin.equals(relation.pin()) || !relation.available()
                || !properties.getExecutionTargetKey().equals(relation.executionTargetKey())
                || !properties.getAdapter().equalsIgnoreCase(relation.adapter())) {
                throw unavailable("上游物理结果与任务固定的模型、加工版本或执行目标不一致");
            }
            String selector = selector(pin.dbtUniqueId());
            if (selectors.putIfAbsent(selector, pin.modelSpecId()) != null) throw unavailable("上游模型使用了重复的运行节点名");
            String sql = "{{ config(materialized='ephemeral', tags=['dts-pinned-dependency'], "
                + "meta={'modelSpecId': '" + pin.modelSpecId() + "', 'modelRevision': " + pin.modelRevision()
                + ", 'modelChecksum': '" + pin.modelChecksum() + "', 'implementationRevision': " + pin.implementationRevision()
                + ", 'implementationChecksum': '" + pin.implementationChecksum() + "'}) }}\n"
                + "-- model " + pin.modelSpecId() + "/" + pin.modelRevision() + "/" + pin.modelChecksum()
                + "; implementation " + pin.implementationRevision() + "/" + pin.implementationChecksum() + "\n"
                + "select * from " + identifier(relation.databaseName()) + "." + identifier(relation.schemaName())
                + "." + identifier(relation.identifier()) + "\n";
            artifacts.add(new CandidateArtifact("models/.dts-pinned-dependencies/" + selector + ".sql",
                checksum(sql), sql, "EPHEMERAL", "ephemeral"));
        }
        if (!unique.isEmpty()) throw unavailable("上游模型物理结果不完整");
        return artifacts.stream().sorted(Comparator.comparing(CandidateArtifact::path)).toList();
    }

    static List<CandidateArtifactEntry> attach(List<CandidateArtifactEntry> entries, List<CandidateArtifact> dependencies) {
        if (dependencies.isEmpty()) return entries;
        if (entries.isEmpty()) throw unavailable("运行模型范围为空");
        for (CandidateArtifactEntry entry : entries) {
            String selected = selector(entry.dbtUniqueId());
            if (dependencies.stream().anyMatch(dependency -> dependency.path().endsWith("/" + selected + ".sql"))) {
                throw unavailable("上游物理依赖与所选运行节点冲突");
            }
        }
        CandidateArtifactEntry first = entries.getFirst();
        List<CandidateArtifact> files = new ArrayList<>(first.artifacts());
        files.addAll(dependencies);
        List<CandidateArtifactEntry> result = new ArrayList<>(entries);
        result.set(0, new CandidateArtifactEntry(first.modelSpecId(), first.modelRevision(), first.modelChecksum(),
            first.implementationRevision(), first.implementationChecksum(), first.dbtUniqueId(), List.copyOf(files)));
        return List.copyOf(result);
    }

    private static String selector(String uniqueId) {
        if (uniqueId == null || !uniqueId.matches("^model\\.[A-Za-z_][A-Za-z0-9_]*\\.[A-Za-z_][A-Za-z0-9_]*$")) {
            throw unavailable("上游模型缺少有效运行节点引用");
        }
        return uniqueId.substring(uniqueId.lastIndexOf('.') + 1);
    }

    private static String identifier(String value) {
        if (value == null || !value.matches("^[A-Za-z_][A-Za-z0-9_]*$")) throw unavailable("上游物理目标名称无效");
        return "\"" + value + "\"";
    }

    private static String checksum(String sql) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sql.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static PlanExecutionException unavailable(String message) {
        return new PlanExecutionException("MODEL_OPERATIONAL_UPSTREAM_UNAVAILABLE", message, PlanExecutionException.Kind.CONFLICT);
    }

    public record Pin(UUID modelSpecId, int modelRevision, String modelChecksum,
        int implementationRevision, String implementationChecksum, String dbtUniqueId) {}
    public record Relation(Pin pin, String executionTargetKey, String adapter,
        String databaseName, String schemaName, String identifier, boolean available,UUID dataRunGroupId,java.time.Instant observedAt,
        ModelRunPlanContract.ConfirmedTable confirmedTable, String actualType) {
        public Relation(Pin pin,String target,String adapter,String database,String schema,String identifier,boolean available,
                UUID group,java.time.Instant observedAt,ModelRunPlanContract.ConfirmedTable confirmedTable) {
            this(pin,target,adapter,database,schema,identifier,available,group,observedAt,confirmedTable,null);
        }
        public Relation(Pin pin,String target,String adapter,String database,String schema,String identifier,boolean available,
                UUID group,java.time.Instant observedAt) {
            this(pin,target,adapter,database,schema,identifier,available,group,observedAt,null);
        }
        public Relation(Pin pin,String target,String adapter,String database,String schema,String identifier,boolean available) {
            this(pin,target,adapter,database,schema,identifier,available,null,null);
        }
    }

    public List<Relation> forBinding(String tenant,UUID plan,UUID binding,List<Pin> requested) {
        var pins=checkedPins(tenant,plan,requested);
        return checkedRelations(pins,snapshots.findBindingDependencyRelations(tenant,binding,pins.keySet().stream().sorted().toList()));
    }

    public List<Relation> forPreview(String tenant,UUID plan,String environment,List<Pin> requested) {
        var pins=checkedPins(tenant,plan,requested);
        return checkedRelations(pins,snapshots.findPreviewDependencyRelations(tenant,environment,properties.getExecutionTargetKey(),
            pins.keySet().stream().sorted().toList()));
    }

    private Map<UUID,Pin> checkedPins(String tenant,UUID plan,List<Pin> requested) {
        if(requested.size()>100) throw unavailable("一次计划最多引用100个外部模型");
        var pins=new LinkedHashMap<UUID,Pin>();
        for(var pin:requested) {
            var previous=pins.putIfAbsent(pin.modelSpecId(),pin);
            if(previous!=null && !previous.equals(pin)) throw unavailable("上游模型包含冲突的固定版本");
        }
        access.requireModels(tenant,plan,pins.keySet());
        return pins;
    }

    private List<Relation> checkedRelations(Map<UUID,Pin> pins,List<Relation> rows) {
        // A structure build alone, a failed run or a fenced result leaves the upstream without data, like no result at all.
        var withoutData=new LinkedHashMap<>(pins);
        rows.stream().filter(row -> row.available() && (row.dataRunGroupId()!=null || row.confirmedTable()!=null) && row.observedAt()!=null)
            .forEach(row -> withoutData.remove(row.pin().modelSpecId()));
        // A view never gets a data result. The task bundle lacks its definition: deployed before views were packed,
        // or before the view was built and verified in this environment.
        var views=rows.stream().filter(row -> withoutData.containsKey(row.pin().modelSpecId()) && "VIEW".equalsIgnoreCase(row.actualType()))
            .map(row -> name(withoutData.get(row.pin().modelSpecId()))).sorted().toList();
        if(!views.isEmpty()) {
            throw unavailable("上游模型 "+String.join("、",views)+" 是视图，本任务的依赖包里没有它的定义（任务部署较早，或部署时视图还没在当前环境建好）。"
                + "请确认视图已建好，再重新同步默认加工任务或重新部署本任务");
        }
        if(!withoutData.isEmpty()) {
            String names=withoutData.values().stream().map(OperationalModelDependencies::name).sorted()
                .collect(java.util.stream.Collectors.joining("、"));
            throw unavailable("上游模型 "+names+" 在当前环境还没有可用的数据结果（只建了表、数据运行未成功或数据已失效），"
                + "请先完成它的数据运行：本任务里的模型请勾选后一起运行，不在本任务里的请先运行包含它的任务，或把它加入本任务并重新部署");
        }
        if(rows.size()!=pins.size()) throw unavailable("外部上游尚无当前环境的可用数据结果");
        for(var row:rows) {
            var pin=pins.remove(row.pin().modelSpecId());
            if(!row.pin().equals(pin)) throw unavailable("上游模型 "+name(row.pin())+" 的最新数据结果与任务固定的版本不一致，"
                + "请先运行上游的固定版本，或重新部署任务");
            if(!properties.getExecutionTargetKey().equals(row.executionTargetKey()) || !properties.getAdapter().equalsIgnoreCase(row.adapter())) {
                throw unavailable("上游模型 "+name(pin)+" 的数据结果不在当前运行目标上");
            }
        }
        return List.copyOf(rows);
    }

    private static String name(Pin pin) {
        return pin.dbtUniqueId()==null ? pin.modelSpecId().toString() : pin.dbtUniqueId().substring(pin.dbtUniqueId().lastIndexOf('.')+1);
    }
}
