package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Read-only deletion preview. The deletion transaction and committed cleanup ledgers own admission and effects. */
@Service
public class ModelDeletionService {
    public record Preview(int modelCount, int taskCount, int runCount) {}
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    public ModelDeletionService(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc=jdbc;
        this.mapper=mapper;
    }

    public Preview preview(String tenant, UUID id) {
        String json;
        try {
            json=jdbc.queryForObject("select modeling_delete_models(?,array[?]::uuid[],false)::text",String.class,tenant,id);
        } catch (DataAccessException failure) {
            // Translate only the deletion function's explicit business refusals; all other SQL failures propagate.
            String message=failure.getMostSpecificCause().getMessage();
            for (String code : java.util.List.of("MODEL_SPEC_DELETE_REFERENCED","MODEL_SPEC_DELETE_RUNNING","MODEL_SPEC_DELETE_SCOPE_CHANGED")) {
                if (message != null && message.contains(code)) {
                    String text=switch(code) {
                        case "MODEL_SPEC_DELETE_REFERENCED" -> "模型仍被其他模型引用，请先解除依赖后再删除。";
                        case "MODEL_SPEC_DELETE_RUNNING" -> "相关任务正在运行或等待派发，请先停止或等待结束后再删除。";
                        default -> "删除范围已变化，请刷新后重试。";
                    };
                    var error=new ModelSpecException(code,text,ModelSpecException.Kind.CONFLICT,java.util.Map.of("modelSpecId",id));
                    error.initCause(failure);
                    throw error;
                }
            }
            throw failure;
        }
        try {
            return mapper.readValue(json,Preview.class);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Model deletion preview is invalid",failure);
        }
    }

}
