package com.yuzhi.dts.platform.service.audit;

import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.regex.Pattern;

/** Reviewed HTTP actions only. Unknown routes keep their visible catalog-miss evidence. */
public final class PlatformHttpAuditCatalog {
    private PlatformHttpAuditCatalog() {}
    private record Route(String method, Pattern path, String code, String title, String kind,
        String module, String moduleTitle, String resource) {}
    private static final List<Route> ROUTES = List.of(
        route("GET", "/api/modeling/model-specs", "PLATFORM_MODEL_SPEC_LIST", "查看模型列表", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/model-specs/creation-context", "PLATFORM_MODEL_CONTEXT_VIEW", "查看建模上下文", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("POST", "/api/modeling/model-specs/workbench-summaries", "PLATFORM_MODEL_SUMMARY_QUERY", "查询模型工作台摘要", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/model-specs/([^/]+)", "PLATFORM_MODEL_SPEC_VIEW", "查看模型详情", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/model-specs/([^/]+)/revisions/[^/]+", "PLATFORM_MODEL_SPEC_REVISION_VIEW", "查看模型版本", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/model-specs/([^/]+)/stage-gates", "PLATFORM_MODEL_SPEC_GATES_VIEW", "查看模型阶段检查", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/model-specs/([^/]+)/dependencies", "PLATFORM_MODEL_SPEC_DEPENDENCIES_VIEW", "查看模型依赖", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/dimension-definitions", "PLATFORM_DIMENSION_LIST", "查看维度定义列表", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/dimension-definitions/([^/]+)", "PLATFORM_DIMENSION_VIEW", "查看维度定义详情", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/standards", "PLATFORM_STANDARD_LIST", "查看数据标准列表", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/standards/([^/]+)", "PLATFORM_STANDARD_VIEW", "查看数据标准详情", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("POST", "/api/modeling/plans/[^/]+/release-candidates/([^/]+)/publish", "PLATFORM_RELEASE_CANDIDATE_PUBLISH", "发布模型候选版本", "PUBLISH", "modeling.models", "模型工作台", "model_spec"),
        route("POST", "/api/modeling/plans/([^/]+)/release-candidates/structure-builds", "PLATFORM_STRUCTURE_BUILD_START", "启动模型结构构建", "EXECUTE", "modeling.plan", "数据规划", "modeling.plan"),
        route("GET", "/api/modeling/plans/([^/]+)/release-candidates/build-waits", "PLATFORM_BUILD_WAIT_LIST", "查看模型构建等待", "QUERY", "modeling.plan", "数据规划", "modeling.plan"),
        route("GET", "/api/modeling/plans", "PLATFORM_PLAN_LIST", "查看数仓规划列表", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/plans/([^/]+)", "PLATFORM_PLAN_VIEW", "查看数仓规划详情", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("POST", "/api/modeling/plans/([^/]+)/materialization-plans/preview", "PLATFORM_MATERIALIZATION_PREVIEW", "预览模型物化计划", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/sql/saved-queries", "PLATFORM_SQL_SAVED_QUERY_LIST", "查看已保存查询列表", "QUERY", "sql.workbench", "SQL 工作台", "explore.savedQuery"),
        route("GET", "/api/sql/query-datasets/published", "PLATFORM_SQL_QUERY_DATASET_LIST", "查看可查询数据集列表", "QUERY", "sql.workbench", "SQL 工作台", "catalog.dataset"),
        route("GET", "/api/sql/saved-queries/([^/]+)", "PLATFORM_SQL_SAVED_QUERY_VIEW", "查看已保存查询", "QUERY", "sql.workbench", "SQL 工作台", "explore.savedQuery"),
        route("GET", "/api/infra/data-source-selections", "PLATFORM_DATA_SOURCE_SELECTION", "查看数据源选择", "QUERY", "foundation.integration", "数据接入与开发", "integration_task"),
        route("GET", "/api/ingestion/tasks/list", "PLATFORM_INGESTION_TASK_LIST", "查看接入任务列表", "QUERY", "foundation.integration", "数据接入与开发", "integration_task"),
        route("GET", "/api/ingestion/tasks", "PLATFORM_INGESTION_TASKS", "查看接入任务", "QUERY", "foundation.integration", "数据接入与开发", "integration_task"),
        route("GET", "/api/ingestion/tasks/executions/governance-overview", "PLATFORM_INGESTION_GOVERNANCE", "查看接入治理概览", "QUERY", "foundation.integration", "数据接入与开发", "integration_task"),
        route("GET", "/api/ingestion/tasks/executions/observability", "PLATFORM_INGESTION_OBSERVABILITY", "查看接入运行观测", "QUERY", "foundation.integration", "数据接入与开发", "integration_task"),
        route("GET", "/api/ingestion/connectors/capabilities", "PLATFORM_CONNECTOR_CAPABILITY", "查看连接器能力", "QUERY", "foundation.integration", "数据接入与开发", "integration_task"),
        route("GET", "/api/ingestion/default-destination", "PLATFORM_INGESTION_DEFAULT", "查看默认接入目标", "QUERY", "foundation.integration", "数据接入与开发", "integration_task"),
        route("GET", "/api/ingestion/templates", "PLATFORM_INGESTION_TEMPLATE", "查看接入模板", "QUERY", "foundation.integration", "数据接入与开发", "integration_task"),
        route("GET", "/api/etl/dbt/sync/status", "PLATFORM_DBT_SYNC_STATUS", "查看模型同步状态", "QUERY", "foundation.integration", "数据接入与开发", "integration_task"),
        route("GET", "/api/development/scripts", "PLATFORM_DEVELOPMENT_SCRIPT_LIST", "查看开发脚本列表", "QUERY", "foundation.integration", "数据接入与开发", "integration_task"),
        route("GET", "/api/ingestion/tasks/([^/]+)", "PLATFORM_INGESTION_TASK_VIEW", "查看接入任务详情", "QUERY", "foundation.integration", "数据接入与开发", "integration_task"),
        route("GET", "/api/ingestion/tasks/([^/]+)/executions/latest", "PLATFORM_INGESTION_TASK_EXECUTION_VIEW", "查看接入任务最新执行", "QUERY", "foundation.integration", "数据接入与开发", "integration_task"),
        route("GET", "/api/catalog/tables", "PLATFORM_CATALOG_TABLE_LIST", "查看数据表资产", "QUERY", "catalog.assets", "数据资产目录", "catalog.dataset"),
        route("GET", "/api/catalog/assets-v2", "PLATFORM_CATALOG_ASSET_LIST", "浏览数据资产目录", "QUERY", "catalog.assets", "数据资产目录", "catalog.dataset"),
        route("GET", "/api/catalog/access/requests/mine", "PLATFORM_CATALOG_ACCESS_REQUEST_LIST", "查看我的数据集访问申请", "QUERY", "catalog.assets", "数据资产目录", "catalog.dataset")
    );
    private static Route route(String method, String path, String code, String title, String kind,
        String module, String moduleTitle, String resource) {
        return new Route(method, Pattern.compile(path), code, title, kind, module, moduleTitle, resource);
    }
    public static boolean apply(String method, String uri, AuditForwarderService.PendingAuditEvent event) {
        for (Route route : ROUTES) {
            var match = route.path().matcher(uri);
            if (!route.method().equals(method) || !match.matches()) continue;
            event.action = route.title(); event.summary = route.title(); event.operationType = route.kind();
            event.module = route.module(); event.resourceType = route.resource();
            event.resourceId = match.groupCount() > 0 ? match.group(1) : null;
            event.disableDefaultResourceFallback = true;
            event.metadata = new LinkedHashMap<>(event.metadata == null ? Map.of() : event.metadata);
            event.metadata.put("actionCode", route.code());
            return true;
        }
        return false;
    }
    public static String queryFingerprint(jakarta.servlet.http.HttpServletRequest request) {
        try {
            byte[] bytes = new com.fasterxml.jackson.databind.ObjectMapper().writer()
                .with(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                .writeValueAsBytes(new java.util.TreeMap<>(request.getParameterMap()));
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception failure) {
            return java.util.UUID.randomUUID().toString();
        }
    }

}
