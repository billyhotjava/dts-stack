package com.yuzhi.dts.platform.service.ingestion;

import com.yuzhi.dts.platform.security.modeling.ModelingIdentityException;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser;
import com.yuzhi.dts.platform.service.modeling.ModelIngestionTargetService;
import com.yuzhi.dts.platform.service.modeling.ResModelService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ResModelResolver {
    private final ModelIngestionTargetService models;
    private final String tenant;
    private final ModelingIdentityService identities;
    private final IngestionServiceClient ingestion;

    public ResModelResolver(@Lazy ModelIngestionTargetService models, ModelingIdentityService identities,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant, IngestionServiceClient ingestion) {
        this.models = models;
        this.identities = identities;
        this.tenant = tenant;
        this.ingestion = ingestion;
    }

    public List<Map<String, Object>> importModels(UUID source, List<?> bindings) {
        if (bindings.isEmpty()) return List.of();
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        String id = authentication != null && authentication.isAuthenticated()
            && authentication.getPrincipal() instanceof OAuth2AuthenticatedPrincipal principal
            ? principal.getAttribute("directory_user_id") : null;
        ModelingUser user;
        try {
            user = identities.resolve(id);
        } catch (ModelingIdentityException ex) {
            throw new ResponseStatusException(HttpStatus.valueOf(ex.status()), ex.getMessage(), ex);
        }
        var visible = identities.withIdentity(user, () -> models.candidatesForUser(tenant, user.id())).stream()
            .collect(Collectors.toMap(model -> model.id().toString(), model -> model));
        var result = new ArrayList<Map<String, Object>>();
        for (var binding : bindings) {
            if (!(binding instanceof Map<?, ?> row) || !(row.get("table") instanceof String table)
                || !(row.get("projectId") instanceof String project)) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "RES 模型关联信息不完整");
            }
            var model = visible.get(row.get("modelId"));
            if (model != null && model.planId().toString().equals(row.get("planId")) && ResModelService.matches(model, source, table)) {
                result.add(Map.of("table", table, "projectId", project, "name", model.name(), "modelId", model.id().toString(),
                    "planId", model.planId().toString(), "planName", row.get("planName")));
            }
        }
        return result;
    }

    public void requireCurrent(UUID source, String table) {
        var response = ingestion.resCases(Map.of("targetDataSourceId", source.toString()));
        if (response.getStatus() != 200 || response.getData() == null || !(response.getData().get("projects") instanceof List<?> bindings)) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "无法核对 RES 源模型");
        }
        if (importModels(source, bindings).stream().noneMatch(m -> table.equals(m.get("table")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "请在数据建模中核对 RES 源模型和专用表");
        }
    }
}
