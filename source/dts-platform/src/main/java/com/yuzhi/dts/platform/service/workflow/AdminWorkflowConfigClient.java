package com.yuzhi.dts.platform.service.workflow;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.config.PlatformOutboundAdminProperties;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayEnvelope;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayException;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayRequestOptions;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayTarget;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayTransport;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriComponentsBuilder;

@Component
public class AdminWorkflowConfigClient {

    public static final String SYSTEM = "system";
    public static final String AUTO_REASON = "未配置审核节点，系统自动通过";

    /** These workflows use a single review decision. Dataset access has its own scoped, ordered tasks. */
    public enum Workflow {
        INGESTION_STORAGE, METADATA_CHANGE, STANDARD_ATTACHMENT, DATA_FILLING, ASSET_LIFECYCLE
    }

    public boolean automatic(Workflow workflow) {
        return reviewerRole(workflow) == null;
    }

    public void requireReviewer(Workflow workflow) {
        String role = reviewerRole(workflow);
        if (role != null && !SecurityUtils.hasCurrentUserAnyOfAuthorities(role)) {
            throw new AccessDeniedException("当前账号不具备该流程配置的审核角色");
        }
    }

    private String reviewerRole(Workflow workflow) {
        var templates = listEnabledTemplates(workflow.name());
        if (templates.isEmpty()) return null;
        // Admin returns enabled templates in descending priority order.
        var template = templates.getFirst();
        if (template.steps().size() > 1 || (template.ownerScope() != null && !"ANY".equals(template.ownerScope())) ||
            StringUtils.hasText(template.classificationMin()) || StringUtils.hasText(template.classificationMax()) ||
            template.steps().stream().anyMatch(step -> Boolean.TRUE.equals(step.deptBinding()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该流程仅支持通用的单个审批节点，请检查工作流配置");
        }
        return template.steps().isEmpty() ? null : template.steps().getFirst().approverRole();
    }

    private static final ParameterizedTypeReference<AdminGatewayEnvelope<List<WorkflowTemplateDto>>> TEMPLATE_LIST_ENVELOPE =
        new ParameterizedTypeReference<>() {};

    private final AdminGatewayTransport transport;
    private final PlatformOutboundAdminProperties props;

    public AdminWorkflowConfigClient(AdminGatewayTransport transport, PlatformOutboundAdminProperties props) {
        this.transport = transport;
        this.props = props;
    }

    public List<WorkflowTemplateDto> listEnabledTemplates(String workflowType) {
        if (!props.isEnabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "管理端审批配置服务未启用");
        }
        List<WorkflowTemplateDto> templates;
        try {
            templates = transport.exchangeEnvelopeData(
                AdminGatewayTarget.API,
                org.springframework.http.HttpMethod.GET,
                buildSuffix("/platform/workflows/templates", Map.of("type", workflowType)),
                null,
                TEMPLATE_LIST_ENVELOPE,
                AdminGatewayRequestOptions.defaults()
            );
        } catch (AdminGatewayException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "读取审批配置失败，请稍后重试", ex);
        }
        if (templates == null || templates.stream().anyMatch(template ->
            template == null || !workflowType.equals(template.workflowType()) || !Boolean.TRUE.equals(template.enabled()) ||
            template.steps() == null || template.steps().stream().anyMatch(step -> step == null || !StringUtils.hasText(step.approverRole()))
        )) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "管理端返回的审批配置不完整");
        }
        return templates;
    }

    private String buildSuffix(String suffix, Map<String, ?> params) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromPath(suffix);
        if (params != null && !params.isEmpty()) {
            params.forEach(builder::queryParam);
        }
        return builder.build(true).toUriString();
    }
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WorkflowTemplateDto(
        UUID id,
        String workflowType,
        String name,
        Boolean enabled,
        Integer priority,
        String ownerScope,
        String classificationMin,
        String classificationMax,
        List<WorkflowStepDto> steps
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WorkflowStepDto(Integer stepOrder, String approverRole, Boolean deptBinding) {}
}
