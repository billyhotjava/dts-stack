package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.ImplementationInput;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.UpstreamModelInput;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Logical relationship and reference-test intent. SQL joins remain separately authored implementation settings. */
public final class ModelRelationshipIntent {
    public record Key(String factField,String dimensionField) {}
    public record Intent(UUID dimensionModelSpecId,int dimensionRevision,String dimensionChecksum,String cardinality,
        List<Key> keys,boolean referenceCheck,String nullPolicy) {}
    private static final Set<String> FIELDS=Set.of("dimensionModelSpecId","dimensionRevision","dimensionChecksum","cardinality","keys","referenceCheck","nullPolicy");
    private ModelRelationshipIntent() {}

    public static List<Intent> read(Map<String,Object> settings) {
        return read(settings,false);
    }

    /** A private design draft may retain unfinished key selections; executable admission remains strict. */
    public static List<Intent> readDraft(Map<String,Object> settings) {
        return read(settings,true);
    }

    private static List<Intent> read(Map<String,Object> settings,boolean draft) {
        Object value=settings.get("relationshipIntents");
        if (value==null) return List.of();
        if (!(value instanceof List<?> rows) || rows.size()>32) throw invalid("模型关系最多32条");
        var result=new java.util.ArrayList<Intent>(); var dimensions=new java.util.HashSet<UUID>();
        for (var row:rows) {
            if (!(row instanceof Map<?,?> entry) || !entry.keySet().equals(FIELDS)) throw invalid("模型关系字段不完整或含不支持的配置");
            UUID dimension=UUID.fromString(text(entry,"dimensionModelSpecId"));
            if (!dimensions.add(dimension)) throw invalid("同一维度关系不能重复");
            String revision=text(entry,"dimensionRevision");
            if (!revision.matches("[1-9][0-9]{0,8}")) throw invalid("维度修订无效");
            String checksum=text(entry,"dimensionChecksum");
            if (!checksum.matches("[a-f0-9]{64}")) throw invalid("维度校验值无效");
            String cardinality=text(entry,"cardinality"),nullPolicy=text(entry,"nullPolicy");
            if (!Set.of("ONE_TO_ONE","MANY_TO_ONE","ONE_TO_MANY").contains(cardinality)
                || !Set.of("IGNORE","FAIL").contains(nullPolicy) || !(entry.get("referenceCheck") instanceof Boolean check)) throw invalid("请明确关系基数、空键策略及引用检测意图");
            if (!(entry.get("keys") instanceof List<?> keys) || (!draft && keys.isEmpty()) || keys.size()>8) throw invalid("关系需配置1至8组字段对应");
            var pairs=new java.util.ArrayList<Key>(); var facts=new java.util.HashSet<String>(); var targets=new java.util.HashSet<String>();
            for (var key:keys) {
                if (!(key instanceof Map<?,?> pair) || !pair.keySet().equals(Set.of("factField","dimensionField"))) throw invalid("关系字段对应格式无效");
                String fact=text(pair,"factField"),target=text(pair,"dimensionField");
                if (!draft || !fact.isBlank()) fact=identifier(fact);
                if (!draft || !target.isBlank()) target=identifier(target);
                if ((!fact.isBlank() && !facts.add(fact)) || (!target.isBlank() && !targets.add(target))) throw invalid("关系字段对应不能重复");
                pairs.add(new Key(fact,target));
            }
            if (!draft && check && pairs.size()!=1) throw invalid("当前引用检测仅支持单字段；复合键请保留逻辑关系并另行配置受支持的检测规则");
            result.add(new Intent(dimension,Integer.parseInt(revision),checksum,cardinality,List.copyOf(pairs),check,nullPolicy));
        }
        return List.copyOf(result);
    }

    public static UpstreamModelInput checkedInput(Intent intent,List<ImplementationInput> inputs) {
        return inputs.stream().filter(UpstreamModelInput.class::isInstance).map(UpstreamModelInput.class::cast)
            .filter(input->input.modelSpecId().equals(intent.dimensionModelSpecId()) && input.revision()==intent.dimensionRevision()
                && input.checksum().equals(intent.dimensionChecksum()) && input.implementationPinned()).findFirst()
            .orElseThrow(()->invalid("可执行引用检测需要已明确配置且固定版本的维度加工输入；逻辑关系不会自动增加SQL依赖"));
    }

    public static String columnTests(List<Intent> intents,List<ImplementationInput> inputs,String column,boolean grainKey) {
        var selected=intents.stream().filter(Intent::referenceCheck).filter(intent->intent.keys().getFirst().factField().equals(column)).toList();
        boolean notNull=grainKey || selected.stream().anyMatch(intent->"FAIL".equals(intent.nullPolicy()));
        if (!notNull && selected.isEmpty()) return "";
        StringBuilder yaml=new StringBuilder("        tests:\n");
        if (notNull) yaml.append("          - not_null\n");
        for (var intent:selected) {
            var input=checkedInput(intent,inputs);
            String[] parts=input.dbtUniqueId().split("\\.");
            if (parts.length!=3 || !"model".equals(parts[0])) throw invalid("维度加工资源名不受支持");
            identifier(parts[1]); String resource=identifier(parts[2]);
            yaml.append("          - relationships:\n              to: \"{{ ref('").append(resource)
                .append("') }}\"\n              field: ").append(intent.keys().getFirst().dimensionField()).append("\n");
        }
        return yaml.toString();
    }
    private static String text(Map<?,?> entry,String key) {
        Object value=entry.get(key); if (value==null) throw invalid("关系字段缺失："+key); return value.toString();
    }
    private static String identifier(String value) {
        if (!value.matches("[A-Za-z_][A-Za-z0-9_]{0,62}")) throw invalid("关系字段或资源名无效"); return value;
    }
    private static IllegalArgumentException invalid(String message) { return new IllegalArgumentException(message); }
}
