package com.yuzhi.dts.platform.repository.modeling;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Bounded reads of canonical model facts; this is not a relationship registry. */
@Repository
public class ModelRelationFactsRepository {
    public record Inputs(UUID modelSpecId,String inputMode,String inputsJson) {}
    private final JdbcTemplate jdbc;
    public ModelRelationFactsRepository(JdbcTemplate platformJdbc) {
        jdbc=new JdbcTemplate(Objects.requireNonNull(platformJdbc.getDataSource()));
        jdbc.setQueryTimeout(5);
    }

    public List<Inputs> currentInputs(String tenant,UUID plan,Collection<UUID> authorizedModels) {
        if (authorizedModels.isEmpty()) return List.of();
        if (authorizedModels.size()>100) throw new IllegalArgumentException("At most 100 authorized model inputs can be queried");
        List<Object> arguments=new ArrayList<>(List.of(tenant,plan)); arguments.addAll(authorizedModels);
        return jdbc.query("""
            select model_spec_id,input_mode,inputs_json::text from modeling_model_implementation
             where tenant_id=? and plan_id=? and model_spec_id in (%s)
            """.formatted(String.join(",",java.util.Collections.nCopies(authorizedModels.size(),"?"))),
            (row,n)->new Inputs(row.getObject("model_spec_id",UUID.class),row.getString("input_mode"),row.getString("inputs_json")),arguments.toArray());
    }
}
