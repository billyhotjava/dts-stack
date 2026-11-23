package com.yuzhi.dts.platform.service.modeling;

import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ReviewedDownstreamTableRepository {
    private final JdbcTemplate jdbc;

    public ReviewedDownstreamTableRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Transactional
    public void confirm(String tenant, UUID candidate, UUID model, ReviewedDownstreamTable table) {
        int count = jdbc.update("""
                update modeling_model_release_candidate_entry set reviewed_table=jsonb_build_object(
                    'source',?::text,'database',?::text,'schema',?::text,'table',?::text,'oid',?::bigint,'columns',?::text,'baseline',?::text,'mode',?::text,'views',to_jsonb(?::text[]))
                 where tenant_id=? and candidate_id=? and model_spec_id=? and reviewed_table is null
                """,table.dataSourceId(),table.databaseName(),table.schemaName(),table.tableName(),table.objectId(),
                table.columnSignature(),table.baseline(),table.mode(),table.dependentViews().toArray(String[]::new),tenant,candidate,model);
        if (count != 1) throw new IllegalStateException("MODEL_TABLE_REUSE_ENTRY_CHANGED");
    }

    public Map<UUID,ReviewedDownstreamTable> confirmed(String tenant, UUID candidate) {
        return jdbc.query("""
                select model_spec_id,reviewed_table->>'source',reviewed_table->>'database',reviewed_table->>'schema',
                       reviewed_table->>'table',(reviewed_table->>'oid')::bigint,reviewed_table->>'columns',reviewed_table->>'baseline',
                       coalesce(reviewed_table->>'mode','REUSE'),
                       case when jsonb_typeof(reviewed_table->'views') = 'array'
                            then array(select jsonb_array_elements_text(reviewed_table->'views'))
                            else '{}'::text[] end
                  from modeling_model_release_candidate_entry where tenant_id=? and candidate_id=? and reviewed_table is not null
                """, rows -> {
            var result = new java.util.HashMap<UUID,ReviewedDownstreamTable>();
            while (rows.next()) {
                var viewsArray = rows.getArray(10);
                var views = viewsArray == null ? java.util.List.<String>of() : java.util.List.of((String[]) viewsArray.getArray());
                result.put(rows.getObject(1,UUID.class),new ReviewedDownstreamTable(UUID.fromString(rows.getString(2)),
                    rows.getString(3),rows.getString(4),rows.getString(5),rows.getLong(6),rows.getString(7),rows.getString(8),rows.getString(9),
                    views));
            }
            return Map.copyOf(result);
        }, tenant,candidate);
    }
}
