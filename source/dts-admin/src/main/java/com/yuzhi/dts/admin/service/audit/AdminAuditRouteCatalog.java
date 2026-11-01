package com.yuzhi.dts.admin.service.audit;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** Reviewed administrative endpoints only. Auth, polling, ingestion and service APIs are excluded. */
public final class AdminAuditRouteCatalog {
    private AdminAuditRouteCatalog() {}
    private static final List<Endpoint> ENDPOINTS = List.of(
        endpoint("GET", "/api/admin/users", "ADMIN_USER_LIST", "查看用户列表", AuditOperationKind.QUERY, "admin_keycloak_user"),
        endpoint("GET", "/api/admin/roles", "ADMIN_ROLE_LIST", "查看角色列表", AuditOperationKind.QUERY, "admin_custom_role"),
        endpoint("GET", "/api/admin/roles/([^/]+)/members", "ADMIN_ROLE_MEMBER_VIEW", "查看角色成员", AuditOperationKind.QUERY, "admin_custom_role"),
        endpoint("GET", "/api/admin/roles/([^/]+)/assignment-users", "ADMIN_ROLE_ASSIGNMENT_USERS_VIEW", "查询角色授权候选人", AuditOperationKind.QUERY, "admin_custom_role"),
        endpoint("GET", "/api/admin/roles/([^/]+)/pre-delete-check", "ADMIN_ROLE_DELETE_CHECK", "检查角色删除影响", AuditOperationKind.QUERY, "admin_custom_role"),
        endpoint("GET", "/api/master-data/personnel/batches", "ADMIN_PERSONNEL_BATCH_LIST", "查看人员导入批次", AuditOperationKind.QUERY, "person_import_batch"),
        endpoint("GET", "/api/master-data/personnel/profiles", "ADMIN_PERSONNEL_PROFILE_LIST", "查看人员主数据", AuditOperationKind.QUERY, "person_profile"),
        endpoint("GET", "/api/master-data/personnel/profiles/([^/]+)", "ADMIN_PERSONNEL_PROFILE_VIEW", "查看人员主数据详情", AuditOperationKind.QUERY, "person_profile"),
        endpoint("POST", "/api/master-data/personnel/import/(?:api|excel|manual)", "ADMIN_PERSONNEL_IMPORT", "导入人员主数据", AuditOperationKind.IMPORT, "person_import_batch"),
        endpoint("GET", "/api/admin/ops/configs", "OPS_CONFIG_VIEW", "查看运维配置", AuditOperationKind.QUERY, "system_config"),
        endpoint("GET", "/api/admin/ops/configs/([^/]+)", "OPS_CONFIG_DETAIL_VIEW", "查看配置项", AuditOperationKind.QUERY, "system_config"),
        endpoint("PUT", "/api/admin/ops/configs/([^/]+)", "OPS_CONFIG_UPDATE", "修改运维配置", AuditOperationKind.UPDATE, "system_config"),
        endpoint("GET", "/api/admin/ops/feature-toggles", "OPS_TOGGLE_VIEW", "查看功能开关", AuditOperationKind.QUERY, "system_config"),
        endpoint("GET", "/api/admin/ops/feature-toggles/([^/]+)", "OPS_CONFIG_DETAIL_VIEW", "查看配置项", AuditOperationKind.QUERY, "system_config"),
        endpoint("PUT", "/api/admin/ops/feature-toggles/([^/]+)", "OPS_TOGGLE_UPDATE", "修改功能开关", AuditOperationKind.UPDATE, "system_config"),
        endpoint("GET", "/api/admin/infra/model-governance-policy", "ADMIN_MODEL_GOVERNANCE_POLICY_VIEW", "查看模型发布治理策略", AuditOperationKind.QUERY, "model_governance_policy"),
        endpoint("GET", "/api/admin/infra/model-governance-policy/impact", "ADMIN_MODEL_GOVERNANCE_POLICY_IMPACT", "查看治理策略切换影响", AuditOperationKind.QUERY, "model_governance_policy"),
        endpoint("PUT", "/api/admin/infra/model-governance-policy", "ADMIN_MODEL_GOVERNANCE_POLICY_UPDATE", "修改模型发布治理策略", AuditOperationKind.UPDATE, "model_governance_policy"),
        endpoint("GET", "/api/admin/infra/settings/([^/]+)", "ADMIN_INTEGRATION_SETTINGS_VIEW", "查看集成配置", AuditOperationKind.QUERY, "infra_settings"),
        endpoint("POST", "/api/admin/infra/settings/([^/]+)", "ADMIN_INTEGRATION_SETTINGS_UPDATE", "保存集成配置", AuditOperationKind.UPDATE, "infra_settings"),
        endpoint("POST", "/api/admin/infra/settings/([^/]+)/test", "ADMIN_INTEGRATION_SETTINGS_TEST", "测试集成配置", AuditOperationKind.TEST, "infra_settings"),
        endpoint("GET", "/api/admin/infra/data-lakes/test-logs", "ADMIN_DATA_SOURCE_TEST_LOG_LIST", "查看数据湖测试记录", AuditOperationKind.QUERY, "infra_connection_test_log"),
        endpoint("GET", "/api/admin/infra/data-lakes/jdbc-drivers", "ADMIN_JDBC_DRIVER_LIST", "查看数据湖驱动目录", AuditOperationKind.QUERY, "jdbc_driver"),
        endpoint("GET", "/api/admin/infra/inceptor/test-logs", "ADMIN_DATA_SOURCE_TEST_LOG_LIST", "查看数据湖测试记录", AuditOperationKind.QUERY, "infra_connection_test_log"),
        endpoint("GET", "/api/admin/infra/inceptor/drivers", "ADMIN_JDBC_DRIVER_LIST", "查看数据湖驱动目录", AuditOperationKind.QUERY, "jdbc_driver"),
        endpoint("GET", "/api/admin/infra/inceptor", "ADMIN_INCEPTOR_CONFIG_VIEW", "查看 Inceptor 配置", AuditOperationKind.QUERY, "infra_data_source"),
        endpoint("GET", "/api/admin/infra/data-lakes", "ADMIN_DATA_SOURCE_LIST", "查看数据湖列表", AuditOperationKind.QUERY, "infra_data_source"),
        endpoint("GET", "/api/admin/infra/data-lakes/([^/]+)", "ADMIN_DATA_SOURCE_VIEW", "查看数据湖详情", AuditOperationKind.QUERY, "infra_data_source"),
        endpoint("POST", "/api/admin/infra/data-lakes", "ADMIN_DATA_SOURCE_CREATE", "新增数据湖", AuditOperationKind.CREATE, "infra_data_source"),
        endpoint("PUT", "/api/admin/infra/data-lakes/([^/]+)", "ADMIN_DATA_SOURCE_UPDATE", "修改数据湖", AuditOperationKind.UPDATE, "infra_data_source"),
        endpoint("DELETE", "/api/admin/infra/data-lakes/([^/]+)", "ADMIN_DATA_SOURCE_DELETE", "删除数据湖", AuditOperationKind.DELETE, "infra_data_source"),
        endpoint("POST", "/api/admin/infra/data-lakes/([^/]+)/default", "ADMIN_DATA_SOURCE_UPDATE", "设置默认数据湖", AuditOperationKind.UPDATE, "infra_data_source"),
        endpoint("POST", "/api/admin/infra/data-lakes/([^/]+)/test", "ADMIN_DATA_SOURCE_TEST", "测试数据湖连接", AuditOperationKind.TEST, "infra_data_source"),
        endpoint("GET", "/api/workflows/templates", "ADMIN_WORKFLOW_TEMPLATE_LIST", "查看审批工作流配置", AuditOperationKind.QUERY, "admin_workflow_template"),
        endpoint("GET", "/api/workflows/templates/([^/]+)", "ADMIN_WORKFLOW_TEMPLATE_VIEW", "查看审批工作流详情", AuditOperationKind.QUERY, "admin_workflow_template"),
        endpoint("POST", "/api/workflows/templates", "ADMIN_WORKFLOW_TEMPLATE_CREATE", "新增审批工作流配置", AuditOperationKind.CREATE, "admin_workflow_template"),
        endpoint("PUT", "/api/workflows/templates/([^/]+)", "ADMIN_WORKFLOW_TEMPLATE_UPDATE", "修改审批工作流配置", AuditOperationKind.UPDATE, "admin_workflow_template"),
        endpoint("DELETE", "/api/workflows/templates/([^/]+)", "ADMIN_WORKFLOW_TEMPLATE_DELETE", "删除审批工作流配置", AuditOperationKind.DELETE, "admin_workflow_template"),
        endpoint("GET", "/api/admin/portal/menus", "ADMIN_PORTAL_MENU_VIEW", "查看门户菜单", AuditOperationKind.QUERY, "portal_menu"),
        endpoint("GET", "/api/audit-entries", "ADMIN_AUDIT_LOG_QUERY", "查询审计日志", AuditOperationKind.QUERY, "audit_entry"),
        endpoint("GET", "/api/audit-entries/export", "ADMIN_AUDIT_LOG_EXPORT", "导出审计日志", AuditOperationKind.EXPORT, "audit_entry"),
        endpoint("GET", "/api/audit-entries/([0-9]+)", "ADMIN_AUDIT_LOG_VIEW", "查看审计日志详情", AuditOperationKind.QUERY, "audit_entry"),
        endpoint("DELETE", "/api/audit-entries", "ADMIN_AUDIT_LOG_PURGE", "请求清空审计日志", AuditOperationKind.DELETE, "audit_entry")
    );

    public static Optional<Match> resolve(String method, String uri) {
        for (Endpoint endpoint : ENDPOINTS) {
            if (!endpoint.method().equals(method)) continue;
            var matcher = endpoint.pattern().matcher(uri);
            if (matcher.matches()) {
                String target = matcher.groupCount() > 0 ? matcher.group(1) : null;
                return Optional.of(new Match(endpoint.code(), endpoint.name(), endpoint.kind(), endpoint.table(), target));
            }
        }
        return Optional.empty();
    }

    private static Endpoint endpoint(String method, String path, String code, String name, AuditOperationKind kind, String table) {
        return new Endpoint(method, Pattern.compile(path), code, name, kind, table);
    }

    private record Endpoint(String method, Pattern pattern, String code, String name, AuditOperationKind kind, String table) {}
    public record Match(String code, String name, AuditOperationKind kind, String table, String target) {}
}
