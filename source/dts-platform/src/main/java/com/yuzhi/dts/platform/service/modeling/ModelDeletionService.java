package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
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

    @org.springframework.beans.factory.annotation.Autowired
    private ModelScheduleAutoFollowService schedules;
    @org.springframework.beans.factory.annotation.Autowired
    private ModelRunPlanService plans;

    public void retireMembers(String tenant, List<UUID> ids, String actor) {
        schedules.retireMembers(tenant,ids,actor,plans);
    }

    public Preview preview(String tenant, UUID id) {
        return preview("select modeling_delete_models(?,array[?]::uuid[],false)::text",tenant,id,Map.of("modelSpecId",id));
    }

    /**
     * Previews deleting the models together: references between them do not count, only references from models
     * outside the set refuse the preview. Task and run totals count each shared task once.
     */
    public Preview previewAll(String tenant, List<UUID> ids) {
        return preview("select modeling_delete_models(?,?::uuid[],false)::text",tenant,
            ids.stream().map(UUID::toString).toArray(String[]::new),Map.of("modelSpecIds",ids));
    }

    private Preview preview(String sql, String tenant, Object models, Map<String,Object> details) {
        String json;
        try {
            json=jdbc.queryForObject(sql,String.class,tenant,models);
        } catch (DataAccessException failure) {
            // Translate only the deletion function's explicit business refusals; all other SQL failures propagate.
            String message=failure.getMostSpecificCause().getMessage();
            for (String code : java.util.List.of("MODEL_SPEC_DELETE_REFERENCED","MODEL_SPEC_DELETE_RUNNING","MODEL_SPEC_DELETE_SCOPE_CHANGED","MODEL_SPEC_DELETE_TASK_SCOPE_PENDING")) {
                if (message != null && message.contains(code)) {
                    String sharedStaging=sharedStaging(message);
                    String text=switch(code) {
                        case "MODEL_SPEC_DELETE_REFERENCED" -> sharedStaging == null
                            ? "模型仍被其他模型引用，请先解除依赖后再删除。"
                            : "模型保存的共用 STG 仍被其他模型使用（" + sharedStaging + "），请把这些模型一起删除，或先删除它们。";
                        case "MODEL_SPEC_DELETE_RUNNING" -> "相关任务正在运行或等待派发，请先停止或等待结束后再删除。";
                        case "MODEL_SPEC_DELETE_TASK_SCOPE_PENDING" -> "相关历史任务的视图范围待恢复，请先同步或重新部署该任务，再核对删除影响。";
                        default -> "删除范围已变化，请刷新后重试。";
                    };
                    var error=new ModelSpecException(code,text,ModelSpecException.Kind.CONFLICT,details);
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

    /** "STG ← model" pairs the deletion function names when a remaining model still compiles in a shared STG. */
    public static String sharedStaging(String message) {
        String marker="MODEL_SPEC_DELETE_REFERENCED: ";
        int start=message.indexOf(marker);
        if (start < 0) return null;
        String pairs=message.substring(start+marker.length()).lines().findFirst().orElse("").strip();
        return pairs.isEmpty() ? null : pairs;
    }

}
