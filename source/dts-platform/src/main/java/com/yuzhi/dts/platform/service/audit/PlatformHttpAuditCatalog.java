package com.yuzhi.dts.platform.service.audit;

import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.regex.Pattern;

/** Reviewed HTTP actions only. Unknown routes keep their visible catalog-miss evidence. */
public final class PlatformHttpAuditCatalog {
    private PlatformHttpAuditCatalog() {}
    private static final String MDM_DOMAINS = "/api/master-data/business-domains";
    private static final String MDM_UUID = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
    private static final String MDM_OBJECTS = MDM_DOMAINS + "/" + MDM_UUID + "/objects";
    private static final String MDM_OBJECT_CODE = "[A-Z][A-Z0-9_]{0,63}";
    private static final String MDM_DEFINITION = MDM_OBJECTS + "/(" + MDM_OBJECT_CODE + ")/definition";
    private static final String MDM_RECORDS = MDM_OBJECTS + "/" + MDM_OBJECT_CODE + "/records";
    private static final String MDM_RECORD = MDM_RECORDS + "/(" + MDM_UUID + ")";
    private record Route(String method, Pattern path, String code, String title, String kind,
        String module, String moduleTitle, String resource) {}
    private static final List<Route> ROUTES = List.of(
        route("GET", "/api/modeling/authorization", "PLATFORM_MODEL_AUTHORIZATION_VIEW", "查看建模权限", "QUERY", "modeling.permissions", "建模权限", "model_spec"),
        route("GET", "/api/modeling/model-specs/workbench", "PLATFORM_MODEL_WORKBENCH_QUERY", "查询模型工作台", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/model-specs/access-capabilities", "PLATFORM_MODEL_ACCESS_CAPABILITIES", "查看模型访问能力", "QUERY", "modeling.permissions", "建模权限", "model_spec"),
        route("GET", "/api/modeling/model-specs/implementation/capabilities", "PLATFORM_MODEL_IMPLEMENTATION_CAPABILITIES", "查看模型实现能力", "QUERY", "modeling.implementation-lifecycle", "模型实现生命周期", "model_spec"),
        route("GET", "/api/modeling/model-specs/similar", "PLATFORM_MODEL_SIMILAR_QUERY", "查询相似模型", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/model-specs/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/build-status", "PLATFORM_MODEL_BUILD_STATUS", "查看模型构建状态", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/model-specs/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/lifecycle", "PLATFORM_MODEL_LIFECYCLE_VIEW", "查看模型生命周期", "QUERY", "modeling.implementation-lifecycle", "模型实现生命周期", "model_spec"),
        route("GET", "/api/modeling/model-specs/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/definition-inputs", "PLATFORM_MODEL_DEFINITION_INPUTS_VIEW", "查看模型定义来源", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("PUT", "/api/modeling/model-specs/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/definition-inputs", "PLATFORM_MODEL_DEFINITION_INPUTS_UPDATE", "修改模型定义来源", "UPDATE", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/model-specs/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/authoring-context", "PLATFORM_MODEL_AUTHORING_CONTEXT", "查看模型编辑上下文", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("POST", "/api/modeling/model-specs/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/authoring-drafts", "PLATFORM_MODEL_AUTHORING_DRAFT_CREATE", "创建模型编辑草稿", "CREATE", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/model-specs/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/data-registration", "PLATFORM_MODEL_DATA_REGISTRATION_VIEW", "查看模型数据登记", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/model-specs/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/delivery-status", "PLATFORM_MODEL_DELIVERY_STATUS", "查看模型交付状态", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/model-specs/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/ingestion-target", "PLATFORM_MODEL_INGESTION_TARGET", "查看模型接入目标", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/model-specs/ingestion-target-candidates", "PLATFORM_MODEL_INGESTION_TARGET_CANDIDATES", "查询可接入的模型表", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/model-specs/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/access-grants", "PLATFORM_MODEL_ACCESS_GRANTS", "查看模型授权", "QUERY", "modeling.permissions", "建模权限", "model_spec"),
        route("GET", "/api/modeling/model-specs/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/access-candidates", "PLATFORM_MODEL_ACCESS_CANDIDATES", "查询模型可授权用户", "QUERY", "modeling.permissions", "建模权限", "model_spec"),
        route("GET", "/api/modeling/model-specs/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/serving-sync", "PLATFORM_MODEL_SERVING_SYNC_STATUS", "查看模型服务同步状态", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("POST", "/api/modeling/model-specs/upstream-availability", "PLATFORM_MODEL_UPSTREAM_AVAILABILITY", "查询模型上游可用性", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("POST", "/api/modeling/model-specs/upstream-fields", "PLATFORM_MODEL_UPSTREAM_FIELDS", "查询模型上游字段", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("POST", "/api/modeling/model-specs/creation-context", "PLATFORM_MODEL_CONTEXT_QUERY", "查询建模上下文", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("DELETE", "/api/modeling/model-specs/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})", "PLATFORM_MODEL_SPEC_DELETE", "删除模型定义", "DELETE", "modeling.models", "模型工作台", "model_spec"),
        route("POST", "/api/modeling/model-specs/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/archive", "PLATFORM_MODEL_SPEC_ARCHIVE", "归档模型定义", "UPDATE", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/data-marts", "PLATFORM_DATA_MART_LIST", "查看数据集市列表", "QUERY", "modeling.architecture.dataMarts", "数据集市", "data_mart"),
        route("GET", "/api/modeling/subject-domains", "PLATFORM_SUBJECT_DOMAIN_LIST", "查看主题域列表", "QUERY", "modeling.architecture.subjectDomains", "主题域", "subject_domain"),
        route("GET", "/api/modeling/warehouse-layers", "PLATFORM_WAREHOUSE_LAYER_LIST", "查看数仓分层", "QUERY", "modeling.plan", "数据规划", "warehouse_layer"),
        route("GET", "/api/modeling/warehouse-plans", "PLATFORM_WAREHOUSE_PLAN_LIST", "查看数仓规划列表", "QUERY", "modeling.plan", "数据规划", "modeling.plan"),
        route("GET", "/api/modeling/warehouse-plans/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})", "PLATFORM_WAREHOUSE_PLAN_VIEW", "查看数仓规划详情", "QUERY", "modeling.plan", "数据规划", "modeling.plan"),
        route("GET", "/api/modeling/warehouse-plans/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/baseline/sources", "PLATFORM_WAREHOUSE_PLAN_SOURCES", "查看数仓规划来源", "QUERY", "modeling.plan", "数据规划", "modeling.plan"),
        route("GET", "/api/modeling/warehouse-plans/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/baseline/categories", "PLATFORM_WAREHOUSE_PLAN_CATEGORIES", "查看数仓规划分类", "QUERY", "modeling.plan", "数据规划", "modeling.plan"),
        route("GET", "/api/modeling/warehouse-plans/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/relationship-graph", "PLATFORM_WAREHOUSE_PLAN_RELATIONSHIPS", "查看数仓规划关系图", "QUERY", "modeling.plan", "数据规划", "modeling.plan"),
        route("POST", "/api/modeling/plans/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/release-candidates/progress", "PLATFORM_MODEL_RELEASE_PROGRESS", "查询模型构建发布进度", "QUERY", "modeling.materialization", "模型物化调度", "modeling.plan"),
        route("POST", "/api/modeling/plans/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/release-candidates/checks", "PLATFORM_MODEL_RELEASE_CHECK", "检查模型构建条件", "EXECUTE", "modeling.materialization", "模型物化调度", "modeling.plan"),
        route("POST", "/api/modeling/plans/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/release-candidates/progress/build", "PLATFORM_MODEL_PROGRESS_BUILD", "启动模型构建", "EXECUTE", "modeling.materialization", "模型物化调度", "modeling.plan"),
        route("POST", "/api/modeling/plans/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/release-candidates/progress/publish", "PLATFORM_MODEL_PROGRESS_PUBLISH", "按上下游顺序发布模型", "PUBLISH", "modeling.materialization", "模型物化调度", "modeling.plan"),
        route("GET", "/api/modeling/plans/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/release-candidates/materializations", "PLATFORM_MODEL_MATERIALIZATION_LIST", "查看模型物化结果", "QUERY", "modeling.materialization", "模型物化调度", "modeling.plan"),
        route("GET", "/api/modeling/plans/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/release-candidates/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})", "PLATFORM_MODEL_RELEASE_CANDIDATE_VIEW", "查看模型候选版本", "QUERY", "modeling.materialization", "模型物化调度", "model_release_candidate"),
        route("POST", "/api/modeling/plans/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/release-candidates/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/publication/retry", "PLATFORM_MODEL_PUBLICATION_RETRY", "重试模型发布", "PUBLISH", "modeling.materialization", "模型物化调度", "model_release_candidate"),
        route("POST", "/api/modeling/plans/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/release-candidates/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/rollback", "PLATFORM_MODEL_PUBLICATION_ROLLBACK", "回滚模型发布", "UPDATE", "modeling.materialization", "模型物化调度", "model_release_candidate"),
        route("POST", "/api/modeling/plans/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/release-candidates/build-waits/cancel", "PLATFORM_MODEL_BUILD_WAIT_CANCEL", "取消模型构建等待", "UPDATE", "modeling.materialization", "模型物化调度", "modeling.plan"),
        route("GET", "/api/modeling/plans/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/release-candidates/workspace", "PLATFORM_MODEL_RELEASE_WORKSPACE", "查看模型发布工作台", "QUERY", "modeling.materialization", "模型物化调度", "modeling.plan"),
        route("GET", "/api/modeling/plans/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/release-candidates/workspace/scope", "PLATFORM_MODEL_RELEASE_SCOPE", "查看模型发布范围", "QUERY", "modeling.materialization", "模型物化调度", "modeling.plan"),
        route("GET", "/api/modeling/plans/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/release-candidates/build-workspace", "PLATFORM_MODEL_BUILD_WORKSPACE", "查看模型构建工作台", "QUERY", "modeling.materialization", "模型物化调度", "modeling.plan"),
        route("GET", "/api/modeling/plans/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/execution-bindings/workspace", "PLATFORM_MODEL_EXECUTION_WORKSPACE", "查看模型运行工作台", "QUERY", "foundation.taskScheduling", "任务调度", "model_execution_binding"),
        route("GET", "/api/modeling/plans/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/execution-bindings/publications", "PLATFORM_MODEL_EXECUTION_PUBLICATIONS", "查看模型可部署版本", "QUERY", "foundation.taskScheduling", "任务调度", "model_execution_binding"),
        route("POST", "/api/modeling/plans/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/execution-bindings/deploy", "PLATFORM_MODEL_EXECUTION_DEPLOY", "部署模型运行配置", "PUBLISH", "foundation.taskScheduling", "任务调度", "model_execution_binding"),
        route("GET", "/api/modeling/plans/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/execution-bindings/planning-default", "PLATFORM_MODEL_EXECUTION_PUBLICATIONS", "查看模型可部署版本", "QUERY", "foundation.taskScheduling", "任务调度", "model_execution_binding"),
        route("POST", "/api/modeling/plans/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/execution-bindings/planning-default/sync", "PLATFORM_MODEL_EXECUTION_DEPLOY", "部署模型运行配置", "PUBLISH", "foundation.taskScheduling", "任务调度", "model_execution_binding"),
        route("POST", "/api/modeling/plans/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/execution-bindings/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/enable", "PLATFORM_MODEL_EXECUTION_ENABLE", "启用模型运行配置", "UPDATE", "foundation.taskScheduling", "任务调度", "model_execution_binding"),
        route("POST", "/api/modeling/plans/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/execution-bindings/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/runs", "PLATFORM_MODEL_EXECUTION_RUN", "运行模型任务", "EXECUTE", "foundation.taskScheduling", "任务调度", "model_execution_binding"),
        route("GET", "/api/modeling/plans/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/execution-bindings/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/recompute-preview", "PLATFORM_MODEL_EXECUTION_WORKSPACE", "查看模型运行工作台", "QUERY", "foundation.taskScheduling", "任务调度", "model_execution_binding"),
        route("GET", "/api/modeling/plans/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/execution-bindings/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/run-plan-options", "PLATFORM_MODEL_EXECUTION_WORKSPACE", "查看模型运行工作台", "QUERY", "foundation.taskScheduling", "任务调度", "model_execution_binding"),
        route("GET", "/api/modeling/plans/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/execution-bindings/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/sources/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/committed-batch/[0-9]+", "PLATFORM_MODEL_EXECUTION_WORKSPACE", "查看模型运行工作台", "QUERY", "foundation.taskScheduling", "任务调度", "model_execution_binding"),
        route("GET", "/api/modeling/plans/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/execution-bindings/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/sources/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/table-snapshot", "PLATFORM_MODEL_EXECUTION_WORKSPACE", "查看模型运行工作台", "QUERY", "foundation.taskScheduling", "任务调度", "model_execution_binding"),
        route("POST", "/api/modeling/plans/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/execution-bindings/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/run-plans", "PLATFORM_MODEL_EXECUTION_RUN", "运行模型任务", "EXECUTE", "foundation.taskScheduling", "任务调度", "model_execution_binding"),
        route("GET", "/api/modeling/plans/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/run-plans/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})", "PLATFORM_MODEL_EXECUTION_WORKSPACE", "查看模型运行工作台", "QUERY", "foundation.taskScheduling", "任务调度", "model_execution_binding"),
        route("POST", "/api/modeling/plans/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/execution-bindings/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/run-policy", "PLATFORM_MODEL_EXECUTION_ENABLE", "启用模型运行配置", "UPDATE", "foundation.taskScheduling", "任务调度", "model_execution_binding"),
        route("GET", "/api/modeling/model-spec-imports/dbt/inspection-jobs", "PLATFORM_MODEL_IMPORT_INSPECTION_LIST", "查看模型包检查任务", "QUERY", "modeling.imports", "模型导入", "model_import"),
        route("POST", "/api/modeling/model-spec-imports/dbt/inspection-jobs", "PLATFORM_MODEL_IMPORT_INSPECTION_START", "启动模型包检查", "EXECUTE", "modeling.imports", "模型导入", "model_import"),
        route("GET", "/api/modeling/model-spec-imports/dbt/inspection-jobs/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})", "PLATFORM_MODEL_IMPORT_INSPECTION_VIEW", "查看模型包检查状态", "QUERY", "modeling.imports", "模型导入", "model_import"),
        route("GET", "/api/modeling/model-spec-imports/dbt/inspection-jobs/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/result", "PLATFORM_MODEL_IMPORT_INSPECTION_RESULT", "查看模型包检查结果", "QUERY", "modeling.imports", "模型导入", "model_import"),
        route("GET", "/api/modeling/model-spec-imports/dbt/preview-jobs", "PLATFORM_MODEL_IMPORT_PREVIEW_LIST", "查看模型导入预览任务", "QUERY", "modeling.imports", "模型导入", "model_import"),
        route("POST", "/api/modeling/model-spec-imports/dbt/preview-jobs", "PLATFORM_MODEL_IMPORT_PREVIEW_START", "启动模型导入预览", "QUERY", "modeling.imports", "模型导入", "model_import"),
        route("GET", "/api/modeling/model-spec-imports/dbt/preview-jobs/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})", "PLATFORM_MODEL_IMPORT_PREVIEW_VIEW", "查看模型导入预览", "QUERY", "modeling.imports", "模型导入", "model_import"),
        route("POST", "/api/modeling/model-spec-imports/configurations", "PLATFORM_MODEL_IMPORT_CONFIGURATION", "保存模型导入配置", "CREATE", "modeling.imports", "模型导入", "model_import"),
        route("GET", "/api/modeling/model-spec-imports/delivery-history", "PLATFORM_MODEL_IMPORT_DELIVERY_HISTORY", "查看模型导入交付历史", "QUERY", "modeling.imports", "模型导入", "model_import"),
        route("GET", "/api/modeling/model-spec-imports/key-mappings", "PLATFORM_MODEL_IMPORT_KEY_MAPPINGS", "查看模型导入标识映射", "QUERY", "modeling.imports", "模型导入", "model_import"),
        route("GET", "/api/modeling/model-spec-imports/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})", "PLATFORM_MODEL_IMPORT_VIEW", "查看模型导入任务", "QUERY", "modeling.imports", "模型导入", "model_import"),
        route("GET", "/api/modeling/model-spec-imports/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/apply", "PLATFORM_MODEL_IMPORT_APPLY_STATUS", "查看模型导入执行状态", "QUERY", "modeling.imports", "模型导入", "model_import"),
        route("POST", "/api/modeling/model-spec-imports/dbt/apply", "PLATFORM_MODEL_IMPORT_APPLY", "执行模型导入", "IMPORT", "modeling.imports", "模型导入", "model_import"),
        route("POST", "/api/modeling/model-spec-imports/resets/preview", "PLATFORM_MODEL_IMPORT_RESET_PREVIEW", "预览模型导入重置", "QUERY", "modeling.imports", "模型导入", "model_import"),
        route("GET", "/api/modeling/model-spec-imports/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/delivery", "PLATFORM_MODEL_IMPORT_DELIVERY_VIEW", "查看模型导入交付详情", "QUERY", "modeling.imports", "模型导入", "model_import"),
        route("POST", "/api/modeling/model-spec-imports/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/retry", "PLATFORM_MODEL_IMPORT_RETRY", "重试模型导入", "EXECUTE", "modeling.imports", "模型导入", "model_import"),
        route("GET", "/api/ingestion/tasks/([0-9]+)/revisions", "PLATFORM_INGESTION_TASK_REVISIONS", "查看接入任务版本", "QUERY", "foundation.integration", "数据接入与开发", "integration_task"),
        route("GET", "/api/ingestion/tasks/([0-9]+)/executions", "PLATFORM_INGESTION_EXECUTION_LIST", "查看接入任务执行记录", "QUERY", "foundation.integration", "数据接入与开发", "integration_task"),
        route("GET", "/api/ingestion/tasks/[0-9]+/executions/([0-9]+)/logs", "PLATFORM_INGESTION_EXECUTION_LOGS", "查看接入任务运行日志", "QUERY", "foundation.integration", "数据接入与开发", "integration_task"),
        route("GET", "/api/ingestion/tasks/[0-9]+/executions/([0-9]+)/runtime-artifacts", "PLATFORM_INGESTION_RUNTIME_ARTIFACT_PREVIEW", "预览接入运行文件", "QUERY", "foundation.integration", "数据接入与开发", "integration_task"),
        route("GET", "/api/ingestion/tasks/[0-9]+/executions/([0-9]+)/file-source", "PLATFORM_INGESTION_FILE_SOURCE_READ", "查看运行文件来源", "QUERY", "foundation.integration", "数据接入与开发", "integration_task"),
        route("POST", "/api/ingestion/tasks/[0-9]+/executions/([0-9]+)/runtime-artifacts/cleanup", "PLATFORM_INGESTION_RUNTIME_ARTIFACT_CLEANUP", "回收接入运行文件", "DELETE", "foundation.integration", "数据接入与开发", "integration_task"),
        route("POST", "/api/ingestion/files/upload-and-parse", "PLATFORM_INGESTION_FILE_PARSE", "上传并解析接入文件", "IMPORT", "foundation.integration", "数据接入与开发", "integration_task"),
        route("POST", "/api/ingestion/tasks", "PLATFORM_INGESTION_TASK_CREATE", "创建接入任务", "CREATE", "foundation.integration", "数据接入与开发", "integration_task"),
        route("PUT", "/api/ingestion/tasks/([0-9]+)", "PLATFORM_INGESTION_TASK_UPDATE", "修改接入任务", "UPDATE", "foundation.integration", "数据接入与开发", "integration_task"),
        route("DELETE", "/api/ingestion/tasks/([0-9]+)", "PLATFORM_INGESTION_TASK_DELETE", "删除接入任务", "DELETE", "foundation.integration", "数据接入与开发", "integration_task"),
        route("POST", "/api/ingestion/tasks/([0-9]+)/execute/async", "PLATFORM_INGESTION_TASK_EXECUTE", "执行接入任务", "EXECUTE", "foundation.integration", "数据接入与开发", "integration_task"),
        route("GET", "/api/ingestion/api/contract", "PLATFORM_INGESTION_API_CONTRACT", "查看接口接入规范", "QUERY", "foundation.integration", "数据接入与开发", "integration_task"),
        route("GET", "/api/ingestion/access/default-policy", "PLATFORM_INGESTION_ACCESS_POLICY", "查看接入访问审批策略", "QUERY", "foundation.integration", "数据接入与开发", "integration_task"),
        route("GET", "/api/sql/v2/executions/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/meta", "PLATFORM_SQL_EXECUTION_METADATA", "查看查询执行信息", "QUERY", "sql.workbench", "SQL 工作台", "query_execution"),
        route("GET", "/api/sql/v2/executions/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/page", "PLATFORM_SQL_EXECUTION_PAGE", "查看查询结果", "QUERY", "sql.workbench", "SQL 工作台", "query_execution"),
        route("GET", "/api/sql/v2/history", "PLATFORM_SQL_EXECUTION_HISTORY", "查看查询历史", "QUERY", "sql.workbench", "SQL 工作台", "query_execution"),
        route("GET", "/api/catalog/tag-categories", "PLATFORM_CATALOG_TAG_CATEGORY_LIST", "查看标签分类", "QUERY", "catalog.tags", "数据标签", "catalog.tag"),
        route("GET", "/api/catalog/tags", "PLATFORM_CATALOG_TAG_LIST", "查看数据标签", "QUERY", "catalog.tags", "数据标签", "catalog.tag"),
        route("GET", "/api/catalog/asset-tags", "PLATFORM_CATALOG_ASSET_TAG_LIST", "查看资产标签", "QUERY", "catalog.tags", "数据标签", "catalog.tag"),
        route("POST", "/api/catalog/governance-workbench/classification-facts", "PLATFORM_CATALOG_CLASSIFICATION_FACTS", "查询资产密级信息", "QUERY", "catalog.classification", "资产密级", "catalog.dataset"),
        route("GET", "/api/catalog/sync/pipelines", "PLATFORM_CATALOG_SYNC_PIPELINES", "查看元数据采集任务", "QUERY", "catalog.metadata", "元数据采集与维护", "catalog.sync"),
        route("GET", "/api/catalog/sync/config", "PLATFORM_CATALOG_SYNC_CONFIGURATION", "查看元数据采集配置", "QUERY", "catalog.metadata", "元数据采集与维护", "catalog.sync"),
        route("GET", "/api/infra/jdbc-drivers", "PLATFORM_JDBC_DRIVER_LIST", "查看数据库驱动", "QUERY", "foundation.dataSources", "数据源", "jdbc_driver"),
        route("GET", "/api/directory/users/resolve", "PLATFORM_DIRECTORY_USER_RESOLVE", "查询用户信息", "QUERY", "directory.users", "用户目录", "directory.user"),
        route("GET", "/api/master-data/organizations", "PLATFORM_MASTER_DATA_ORGANIZATIONS", "查看组织机构主数据", "QUERY", "governance.master-data", "主数据管理", "directory.organization"),
        route("GET", "/api/master-data/people", "PLATFORM_MASTER_DATA_PEOPLE", "查看人员主数据", "QUERY", "governance.master-data", "主数据管理", "directory.user"),
        route("GET", MDM_DOMAINS, "PLATFORM_MDM_DOMAINS", "查看业务主数据可用数据域", "QUERY", "governance.master-data", "主数据管理", "mdm.domain"),
        route("GET", MDM_OBJECTS, "PLATFORM_MDM_OBJECTS", "查看主数据对象", "QUERY", "governance.master-data", "主数据管理", "mdm.business-definition"),
        route("GET", MDM_OBJECTS + "/templates", "PLATFORM_MDM_TEMPLATES", "查看主数据对象模板", "QUERY", "governance.master-data", "主数据管理", "mdm.business-definition"),
        route("POST", MDM_OBJECTS, "PLATFORM_MDM_OBJECT_CREATE", "创建主数据对象", "CREATE", "governance.master-data", "主数据管理", "mdm.business-definition"),
        route("GET", MDM_DEFINITION, "PLATFORM_MDM_DEFINITION_VIEW", "查看主数据对象定义", "QUERY", "governance.master-data", "主数据管理", "mdm.business-definition"),
        route("POST", MDM_DEFINITION + "/versions", "PLATFORM_MDM_DEFINITION_CREATE", "创建主数据对象定义草稿", "CREATE", "governance.master-data", "主数据管理", "mdm.business-definition"),
        route("PUT", MDM_DEFINITION + "/versions/[0-9]+", "PLATFORM_MDM_DEFINITION_UPDATE", "修改主数据对象定义草稿", "UPDATE", "governance.master-data", "主数据管理", "mdm.business-definition"),
        route("POST", MDM_DEFINITION + "/versions/[0-9]+/submit", "PLATFORM_MDM_DEFINITION_SUBMIT", "提交主数据对象定义审批", "UPDATE", "governance.master-data", "主数据管理", "mdm.business-definition"),
        route("POST", MDM_DEFINITION + "/versions/[0-9]+/approve", "PLATFORM_MDM_DEFINITION_APPROVE", "通过主数据对象定义审批", "APPROVE", "governance.master-data", "主数据管理", "mdm.business-definition"),
        route("POST", MDM_DEFINITION + "/versions/[0-9]+/reject", "PLATFORM_MDM_DEFINITION_REJECT", "驳回主数据对象定义审批", "REJECT", "governance.master-data", "主数据管理", "mdm.business-definition"),
        route("POST", MDM_DEFINITION + "/versions/[0-9]+/publish", "PLATFORM_MDM_DEFINITION_PUBLISH", "发布主数据对象定义", "PUBLISH", "governance.master-data", "主数据管理", "mdm.business-definition"),
        route("GET", MDM_RECORDS, "PLATFORM_MDM_RECORDS", "查看主数据记录列表", "QUERY", "governance.master-data", "主数据管理", "mdm.business-record"),
        route("GET", MDM_RECORD, "PLATFORM_MDM_RECORD_VIEW", "查看主数据记录详情", "QUERY", "governance.master-data", "主数据管理", "mdm.business-record"),
        route("POST", MDM_RECORDS, "PLATFORM_MDM_RECORD_CREATE", "新增主数据记录草稿", "CREATE", "governance.master-data", "主数据管理", "mdm.business-record"),
        route("POST", MDM_RECORD + "/versions", "PLATFORM_MDM_RECORD_REVISE", "创建主数据记录修订", "CREATE", "governance.master-data", "主数据管理", "mdm.business-record"),
        route("PUT", MDM_RECORD + "/versions/[0-9]+", "PLATFORM_MDM_RECORD_UPDATE", "修改主数据记录草稿", "UPDATE", "governance.master-data", "主数据管理", "mdm.business-record"),
        route("POST", MDM_RECORD + "/versions/[0-9]+/submit", "PLATFORM_MDM_RECORD_SUBMIT", "提交主数据记录审批", "UPDATE", "governance.master-data", "主数据管理", "mdm.business-record"),
        route("POST", MDM_RECORD + "/versions/[0-9]+/approve", "PLATFORM_MDM_RECORD_APPROVE", "通过主数据记录审批", "APPROVE", "governance.master-data", "主数据管理", "mdm.business-record"),
        route("POST", MDM_RECORD + "/versions/[0-9]+/reject", "PLATFORM_MDM_RECORD_REJECT", "驳回主数据记录审批", "REJECT", "governance.master-data", "主数据管理", "mdm.business-record"),
        route("POST", MDM_RECORD + "/versions/[0-9]+/publish", "PLATFORM_MDM_RECORD_PUBLISH", "发布主数据记录", "PUBLISH", "governance.master-data", "主数据管理", "mdm.business-record"),
        route("POST", MDM_RECORD + "/retire", "PLATFORM_MDM_RECORD_RETIRE", "申请退役主数据记录", "UPDATE", "governance.master-data", "主数据管理", "mdm.business-record"),
        route("POST", MDM_RECORD + "/restore", "PLATFORM_MDM_RECORD_RESTORE", "申请恢复主数据记录", "UPDATE", "governance.master-data", "主数据管理", "mdm.business-record"),
        route("GET", "/api/master-data/object-definitions/project-archive", "PLATFORM_MDM_PROJECT_DEFINITION_VIEW", "查看项目档案对象版本", "QUERY", "governance.master-data", "主数据管理", "mdm.project-archive-definition"),
        route("GET", "/api/master-data/object-definitions/project-archive/template", "PLATFORM_MDM_PROJECT_TEMPLATE_VIEW", "查看项目档案对象模板", "QUERY", "governance.master-data", "主数据管理", "mdm.project-archive-definition"),
        route("POST", "/api/master-data/object-definitions/project-archive/versions", "PLATFORM_MDM_PROJECT_DRAFT_CREATE", "创建项目档案对象草稿", "CREATE", "governance.master-data", "主数据管理", "mdm.project-archive-definition"),
        route("PUT", "/api/master-data/object-definitions/project-archive/versions/([0-9]+)", "PLATFORM_MDM_PROJECT_DRAFT_UPDATE", "修改项目档案对象草稿", "UPDATE", "governance.master-data", "主数据管理", "mdm.project-archive-definition"),
        route("POST", "/api/master-data/object-definitions/project-archive/versions/([0-9]+)/submit", "PLATFORM_MDM_PROJECT_SUBMIT", "提交项目档案对象审批", "UPDATE", "governance.master-data", "主数据管理", "mdm.project-archive-definition"),
        route("POST", "/api/master-data/object-definitions/project-archive/versions/([0-9]+)/approve", "PLATFORM_MDM_PROJECT_APPROVE", "通过项目档案对象审批", "APPROVE", "governance.master-data", "主数据管理", "mdm.project-archive-definition"),
        route("POST", "/api/master-data/object-definitions/project-archive/versions/([0-9]+)/reject", "PLATFORM_MDM_PROJECT_REJECT", "驳回项目档案对象审批", "REJECT", "governance.master-data", "主数据管理", "mdm.project-archive-definition"),
        route("POST", "/api/master-data/object-definitions/project-archive/versions/([0-9]+)/publish", "PLATFORM_MDM_PROJECT_PUBLISH", "发布项目档案对象版本", "PUBLISH", "governance.master-data", "主数据管理", "mdm.project-archive-definition"),
        route("GET", "/api/modeling/model-specs", "PLATFORM_MODEL_SPEC_LIST", "查看模型列表", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/model-specs/creation-context", "PLATFORM_MODEL_CONTEXT_VIEW", "查看建模上下文", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("POST", "/api/modeling/model-specs/workbench-summaries", "PLATFORM_MODEL_SUMMARY_QUERY", "查询模型工作台摘要", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/model-specs/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})", "PLATFORM_MODEL_SPEC_VIEW", "查看模型详情", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/model-specs/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/revisions/[^/]+", "PLATFORM_MODEL_SPEC_REVISION_VIEW", "查看模型版本", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/model-specs/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/stage-gates", "PLATFORM_MODEL_SPEC_GATES_VIEW", "查看模型阶段检查", "QUERY", "modeling.models", "模型工作台", "model_spec"),
        route("GET", "/api/modeling/model-specs/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/dependencies", "PLATFORM_MODEL_SPEC_DEPENDENCIES_VIEW", "查看模型依赖", "QUERY", "modeling.models", "模型工作台", "model_spec"),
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
        route("GET", "/api/catalog/access/requests/mine", "PLATFORM_CATALOG_ACCESS_REQUEST_LIST", "查看我的数据集访问申请", "QUERY", "catalog.assets", "数据资产目录", "catalog.dataset"),
        route("POST", "/api/catalog/metadata-approvals/([^/]+)/approve", "PLATFORM_METADATA_APPROVE", "审批通过元数据变更", "APPROVE", "catalog.metadata", "元数据管理", "catalog_metadata_staging"),
        route("POST", "/api/catalog/metadata-approvals/([^/]+)/reject", "PLATFORM_METADATA_REJECT", "驳回元数据变更", "REJECT", "catalog.metadata", "元数据管理", "catalog_metadata_staging"),
        route("POST", "/api/filling/forms", "PLATFORM_FILL_FORM_CREATE", "创建数据填报表单", "CREATE", "foundation.filling", "数据填报", "fill_form"),
        route("POST", "/api/filling/tasks/([^/]+)/submit", "PLATFORM_FILL_SUBMIT", "提交数据填报", "CREATE", "foundation.filling", "数据填报", "fill_submission"),
        route("POST", "/api/filling/submissions/([^/]+)/review", "PLATFORM_FILL_REVIEW", "审核数据填报", "APPROVE", "foundation.filling", "数据填报", "fill_submission"),
        route("POST", "/api/ingestion/mq/(test|preview|pull)", "PLATFORM_INGESTION_MQ", "消息队列采集操作", "EXECUTE", "foundation.integration", "数据接入与开发", "integration_task"),
        route("POST", "/api/ingestion/realtime/tasks/([^/]+)/(start|stop|trigger-once)", "PLATFORM_INGESTION_REALTIME", "实时采集控制", "EXECUTE", "foundation.integration", "数据接入与开发", "integration_task"),
        route("POST", "/api/ingestion/files/reparse-log", "PLATFORM_INGESTION_LOG_REPARSE", "日志文件模板重解析", "EXECUTE", "foundation.integration", "数据接入与开发", "integration_task"),
        route("POST", "/api/security/sensitive/scans", "PLATFORM_SENSITIVE_SCAN", "执行敏感数据识别扫描", "EXECUTE", "security.sensitive", "敏感数据识别", "security_sensitive_finding"),
        route("POST", "/api/security/masking-jobs/([^/]+)/run", "PLATFORM_MASKING_JOB_RUN", "执行批量脱敏任务", "EXECUTE", "security.masking", "数据脱敏管理", "security_masking_job"),
        route("POST", "/api/security/backup/plans/([^/]+)/trigger", "PLATFORM_BACKUP_TRIGGER", "触发数据备份执行", "EXECUTE", "security.backup", "数据备份与恢复", "security_backup_plan"),
        route("POST", "/api/governance/quality/rules/(from-standard|sync-standards)", "PLATFORM_QUALITY_STANDARD_SYNC", "质量规则标准联动同步", "EXECUTE", "governance.quality", "数据质量管控", "gov_rule"),
        route("POST", "/api/ops/alert-rules/evaluate", "PLATFORM_OPS_ALERT_EVAL", "评估自定义监控告警规则", "EXECUTE", "ops.monitor", "运维监控与告警", "ops_alert_rule"),
        route("GET", "/api/ops/metrics/(resources|performance)", "PLATFORM_OPS_METRICS_VIEW", "查看系统资源与性能监控", "QUERY", "ops.monitor", "运维监控与告警", "ops_metrics"),
        route("POST", "/api/workbench/requirements", "PLATFORM_REQUIREMENT_SUBMIT", "提交用户需求反馈", "CREATE", "workbench.portal", "工作台门户", "workbench_requirement_feedback"),
        route("GET", "/api/notifications", "PLATFORM_NOTIFICATION_LIST", "查看站内通知", "QUERY", "workbench.portal", "工作台门户", "platform_notification")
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
