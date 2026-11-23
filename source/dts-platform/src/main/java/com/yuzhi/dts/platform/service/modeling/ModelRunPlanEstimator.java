package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Budget;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Estimate;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.InputCoverage;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.InputFact;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.InputScope;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** PostgreSQL cost admission. EXPLAIN never uses ANALYZE here and never materializes business rows. */
@Component
public class ModelRunPlanEstimator {
    private static final int MAX_SNAPSHOT_BATCH_GROUPS = 10_000;
    private final DbtTargetConnectionFactory targets;
    private final ObjectMapper json;
    public ModelRunPlanEstimator(DbtTargetConnectionFactory targets,ObjectMapper json) { this.targets=targets; this.json=json; }

    public record Result(ModelRunPlanContract.Target target,List<Estimate> estimates) {}

    public DbtTargetConnectionFactory.RuntimeTarget runtimeTarget() {
        return targets.resolveRuntimeTarget();
    }

    public InputFact inspectTableSnapshot(UUID sourceBindingId, String resolvedVersion, String reference, Instant observedAt) {
        var target = targets.resolveRuntimeTarget();
        if (!"postgres".equalsIgnoreCase(target.type())) {
            throw invalid("当前执行器不支持此目标的物理表快照读取");
        }
        String defaultSchema = target.schema() == null || target.schema().isBlank() ? "public" : target.schema();
        int dot = reference == null ? -1 : reference.indexOf('.');
        String schema = dot > 0 && dot < reference.length() - 1 ? reference.substring(0, dot) : defaultSchema;
        String table = dot > 0 && dot < reference.length() - 1 ? reference.substring(dot + 1) : reference;
        ModelRunPlanContract.identifier(schema);
        ModelRunPlanContract.identifier(table);
        String lowerSchema = schema.toLowerCase(Locale.ROOT);
        if (lowerSchema.startsWith("__dts_") || lowerSchema.startsWith("pg_") || "information_schema".equals(lowerSchema)) {
            throw invalid("系统保留命名空间不能作为模型数据输入");
        }
        try (Connection connection = targets.open(target)) {
            connection.setReadOnly(true);
            connection.setAutoCommit(false);
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            if (target.database() != null && !target.database().equals(connection.getCatalog())) {
                throw invalid("物理表快照连接与任务数据库不一致");
            }
            try {
                try (var rls = connection.createStatement()) {
                    rls.setQueryTimeout(5);
                    rls.execute("set local row_security = off");
                }
                long oid;
                String columnDigest;
                int batchCols;
                try (var meta = connection.prepareStatement("""
                    select c.oid::bigint,
                           md5(jsonb_agg(jsonb_build_array(a.attname,a.atttypid,a.atttypmod,a.attnotnull,
                               a.attidentity,a.attgenerated,pg_get_expr(d.adbin,d.adrelid)) order by a.attnum)::text),
                           count(*) filter (where a.attname in ('_dts_task_id','_dts_batch_id'))
                      from pg_class c
                      join pg_namespace n on n.oid=c.relnamespace
                      join pg_attribute a on a.attrelid=c.oid
                      left join pg_attrdef d on d.adrelid=a.attrelid and d.adnum=a.attnum
                     where n.nspname=? and c.relname=? and c.relkind in ('r','p')
                       and a.attnum>0 and not a.attisdropped
                     group by c.oid
                    """)) {
                    meta.setQueryTimeout(5);
                    meta.setString(1, schema);
                    meta.setString(2, table);
                    try (var rows = meta.executeQuery()) {
                        if (!rows.next()) {
                            throw new ModelSpecException("MODEL_RUN_INPUT_TABLE_NOT_FOUND",
                                "来源物理表 " + schema + "." + table + " 不存在或不是物理表，请先完成数据接入",
                                ModelSpecException.Kind.UNPROCESSABLE);
                        }
                        oid = rows.getLong(1);
                        columnDigest = rows.getString(2);
                        batchCols = rows.getInt(3);
                    }
                }
                if (columnDigest == null || !columnDigest.matches("[0-9a-f]{32}")) {
                    throw invalid("无法读取来源物理表结构摘要");
                }
                String quoted = ModelRunPlanSqlCompiler.quote(schema) + "." + ModelRunPlanSqlCompiler.quote(table);
                String batchId = null;
                long totalRows = 0;
                if (batchCols == 2) {
                    record BatchGroup(String taskId, String batchId, long count) {}
                    List<BatchGroup> groups = new ArrayList<>();
                    try (var query = connection.prepareStatement(
                        "select coalesce(\"_dts_task_id\"::text,''), coalesce(\"_dts_batch_id\"::text,''), count(*) from "
                            + quoted + " group by 1, 2 limit " + (MAX_SNAPSHOT_BATCH_GROUPS + 1))) {
                        query.setQueryTimeout(8);
                        try (var rows = query.executeQuery()) {
                            while (rows.next()) {
                                groups.add(new BatchGroup(rows.getString(1), rows.getString(2), rows.getLong(3)));
                            }
                        }
                    }
                    if (groups.size() <= MAX_SNAPSHOT_BATCH_GROUPS) {
                        groups.sort(Comparator.comparing(BatchGroup::taskId).thenComparing(BatchGroup::batchId));
                        for (var group : groups) totalRows = Math.addExact(totalRows, group.count());
                        var payload = new StringBuilder().append(oid).append(':').append(columnDigest).append(':').append(totalRows);
                        for (var group : groups) {
                            payload.append('\n').append(group.taskId()).append('\0').append(group.batchId()).append('\0').append(group.count());
                        }
                        batchId = "table-snapshot:v1:" + ModelRunPlanSqlCompiler.sha256(payload.toString()).substring(0, 32);
                    }
                }
                if (batchId == null) {
                    try (var countQuery = connection.prepareStatement("select count(*) from " + quoted)) {
                        countQuery.setQueryTimeout(8);
                        try (var rows = countQuery.executeQuery()) {
                            rows.next();
                            totalRows = rows.getLong(1);
                        }
                    }
                    batchId = "table-snapshot:r1:" + ModelRunPlanSqlCompiler.sha256(oid + ":" + columnDigest + ":" + totalRows).substring(0, 32);
                }
                return new InputFact(sourceBindingId, resolvedVersion, 0L, 0L, batchId, totalRows, schema, table,
                    target.dataSourceId().toString(), null, observedAt == null ? Instant.EPOCH : observedAt,
                    InputCoverage.UNSPECIFIED, oid, InputScope.TABLE_SNAPSHOT, columnDigest);
            } finally {
                connection.rollback();
            }
        } catch (SQLException failure) {
            var translated = new ModelSpecException("MODEL_RUN_INPUT_METADATA_UNAVAILABLE",
                "无法读取来源物理表全量快照，请检查表结构、数据权限或稍后重试", ModelSpecException.Kind.UNPROCESSABLE);
            translated.initCause(failure);
            throw translated;
        }
    }
    public void requireInputTarget(InputFact fact) {
        var target = targets.resolveRuntimeTarget();
        if (!target.dataSourceId().toString().equals(fact.dataSourceId())) throw invalid("接入任务与模型运行目标不一致");
        try (Connection connection=targets.open(target)) {
            connection.setReadOnly(true);
            if (target.database()!=null && !target.database().equals(connection.getCatalog())) throw invalid("查询预算连接与任务数据库不一致");
            requireBatchColumns(connection,fact,System.nanoTime()+5_000_000_000L);
        } catch (SQLException failure) {
            var translated=new ModelSpecException("MODEL_RUN_INPUT_METADATA_UNAVAILABLE",
                "无法检查输入批次的来源结构，请稍后重试",ModelSpecException.Kind.UNPROCESSABLE);
            translated.initCause(failure);
            throw translated;
        }
    }
    public Result estimate(List<ModelRunPlanSqlCompiler.Query> queries,List<InputFact> facts,Budget budget) {
        return estimate(queries,facts,budget,List.of());
    }
    public Result estimate(List<ModelRunPlanSqlCompiler.Query> queries,List<InputFact> facts,Budget budget,
        List<ModelRunPlanContract.UpstreamInput> upstreams) {
        var target = targets.resolveRuntimeTarget();
        if (!"postgres".equalsIgnoreCase(target.type())) throw invalid("当前执行器不支持此目标的查询预算估算");
        long inputRows=0;
        for (var fact : facts) {
            if (!target.dataSourceId().toString().equals(fact.dataSourceId())) throw invalid("输入批次不属于当前执行目标");
            if (fact.committedRows()>budget.maxInputRows()-inputRows) throw exceeded();
            inputRows+=fact.committedRows();
        }
        for(var upstream:upstreams) {
            if(upstream.estimatedRows()>budget.maxInputRows()-inputRows) throw exceeded();
            inputRows+=upstream.estimatedRows();
        }
        long deadline=System.nanoTime()+Math.min(budget.timeoutSeconds(),15)*1_000_000_000L;
        try (Connection connection=targets.open(target)) {
            connection.setReadOnly(true);
            connection.setAutoCommit(false);
            if (target.database()!=null && !target.database().equals(connection.getCatalog())) throw invalid("查询预算连接与任务数据库不一致");
            if(connection.getCatalog()==null || connection.getCatalog().isBlank()) throw invalid("无法固定运行数据库身份");
            try {
                List<Estimate> result=new ArrayList<>();
                // Input copies are part of the cost, not hidden behind the model's final LIMIT or output filter.
                for (var fact : facts) {
                    String sql;
                    if (fact.effectiveScope() == InputScope.TABLE_SNAPSHOT) {
                        sql = "select * from " + ModelRunPlanSqlCompiler.quote(fact.schemaName()) + "."
                            + ModelRunPlanSqlCompiler.quote(fact.tableName());
                    } else {
                        requireBatchColumns(connection, fact, deadline);
                        sql = "select * from " + ModelRunPlanSqlCompiler.quote(fact.schemaName()) + "."
                            + ModelRunPlanSqlCompiler.quote(fact.tableName()) + " where \"_dts_task_id\"::text='" + fact.taskId()
                            + "' and \"_dts_batch_id\"::text='" + fact.batchId() + "'";
                    }
                    result.add(explain(connection, "INPUT", fact.sourceBindingId(), sql, deadline));
                }
                for (var query : queries) result.add(explain(connection,"MODEL",query.modelSpecId(),query.sql(),deadline));
                for(var upstream:upstreams) result.add(explain(connection,"UPSTREAM",upstream.pin().modelSpecId(),
                    "select * from "+ModelRunPlanSqlCompiler.quote(upstream.schemaName())+"."+ModelRunPlanSqlCompiler.quote(upstream.identifier()),deadline));
                BigDecimal cost=BigDecimal.ZERO;
                for (var estimate : result) {
                    cost=cost.add(estimate.totalCost());
                    if (cost.compareTo(budget.maxEstimatedCost())>0) throw exceeded();
                    if ("MODEL".equals(estimate.kind())) {
                        if (estimate.outputRows()>budget.maxOutputRowsPerModel()) throw exceeded();
                    }
                }
                return new Result(new ModelRunPlanContract.Target(target.dataSourceId(),connection.getCatalog(),
                    target.schema()==null||target.schema().isBlank()?"public":target.schema(),target.credentialVersionRef()),List.copyOf(result));
            } finally { connection.rollback(); }
        } catch (SQLException failure) {
            var translated=new ModelSpecException("MODEL_RUN_PLAN_ESTIMATE_UNAVAILABLE",
                "无法完成受控查询计划估算，请检查来源字段、数据库状态及预算",ModelSpecException.Kind.UNPROCESSABLE);
            translated.initCause(failure);
            throw translated;
        }
    }

    private void requireBatchColumns(Connection connection,InputFact fact,long deadline) throws SQLException {
        long remaining=deadline-System.nanoTime();
        if (remaining<=0) throw invalid("来源结构检查超时，请稍后重新选择批次");
        try (var statement=connection.prepareStatement("""
            select count(*) from pg_catalog.pg_attribute column_meta
              join pg_catalog.pg_class relation on relation.oid=column_meta.attrelid
              join pg_catalog.pg_namespace namespace on namespace.oid=relation.relnamespace
             where namespace.nspname=? and relation.relname=? and column_meta.attnum>0
               and not column_meta.attisdropped and column_meta.attname in ('_dts_task_id','_dts_batch_id')
            """)) {
            statement.setQueryTimeout((int)Math.max(1,Math.min(5,(remaining+999_999_999L)/1_000_000_000L)));
            statement.setString(1,fact.schemaName());statement.setString(2,fact.tableName());
            try (var rows=statement.executeQuery()) {
                if (!rows.next() || rows.getInt(1)!=2) {
                    throw new ModelSpecException("MODEL_RUN_INPUT_BATCH_COLUMNS_REQUIRED",
                        "所选来源缺少任务与批次标识，请先更新模型表结构并重新采集数据",ModelSpecException.Kind.UNPROCESSABLE);
                }
            }
        }
    }

    private Estimate explain(Connection connection,String kind,UUID id,String sql,long deadline) throws SQLException {
        long remaining=deadline-System.nanoTime();
        if (remaining<=0) throw invalid("查询计划估算超时，请缩小运行范围");
        try (var statement=connection.prepareStatement("explain (format json, analyze false, costs true, verbose false) "+sql)) {
            statement.setQueryTimeout((int)Math.max(1,(remaining+999_999_999L)/1_000_000_000L));
            try (var rows=statement.executeQuery()) {
                if (!rows.next()) throw invalid("数据库未返回查询成本，不能提交运行");
                String text=rows.getString(1);
                if (text==null || text.length()>1_000_000 || rows.next()) throw invalid("数据库查询计划格式或容量不受支持");
                return decode(kind,id,text);
            }
        }
    }

    Estimate decode(String kind,UUID id,String text) {
        try {
            var document=json.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(text);
            if (!document.isArray() || document.size()!=1) throw invalid("数据库未返回唯一查询计划");
            var root=document.get(0).path("Plan");
            var cost=root.path("Total Cost");
            var rows=root.path("Plan Rows");
            if (!cost.isNumber() || cost.decimalValue().signum()<0 || !rows.isIntegralNumber()
                || !rows.canConvertToLong() || rows.longValue()<0) throw invalid("数据库未返回可信的查询成本与输出行数估算");
            return new Estimate(kind,id,cost.decimalValue(),rows.longValue());
        } catch (JsonProcessingException failure) {
            var translated=invalid("无法解析数据库查询成本");
            translated.initCause(failure);
            throw translated;
        }
    }
    private static ModelSpecException exceeded() {
        return new ModelSpecException("MODEL_RUN_PLAN_BUDGET_EXCEEDED","运行输入、输出估算或查询成本超过预算，请缩小范围",
            ModelSpecException.Kind.UNPROCESSABLE);
    }
    private static ModelSpecException invalid(String message) {
        return new ModelSpecException("MODEL_RUN_PLAN_COST_UNKNOWN",message,ModelSpecException.Kind.UNPROCESSABLE);
    }
}
