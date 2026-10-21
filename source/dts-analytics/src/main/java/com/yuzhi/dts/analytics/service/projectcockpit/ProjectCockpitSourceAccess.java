package com.yuzhi.dts.analytics.service.projectcockpit;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.yuzhi.dts.analytics.service.AnalyticsClassificationClient;
import com.yuzhi.dts.analytics.service.AnalyticsSessionService;
import com.yuzhi.dts.analytics.service.JdbcDetailsResolver;
import com.yuzhi.dts.analytics.service.PlatformPermissionClient;
import com.yuzhi.dts.analytics.web.support.PlatformContext;
import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** Authorizes the registered physical sources before the cockpit reads any business rows. */
@Component
public class ProjectCockpitSourceAccess {
    private static final String SOURCES_SQL = """
        select 1 from public.ods_project_subject_domain_v2 o
        cross join public.biz_dwd_project_node_v2 d where 1 = 0
        """;
    private final ProjectCockpitWarehouseProperties properties;
    private final JdbcDetailsResolver jdbc;
    private final AnalyticsClassificationClient classifications;
    private final PlatformPermissionClient permissions;
    private final AnalyticsSessionService sessions;

    public ProjectCockpitSourceAccess(ProjectCockpitWarehouseProperties properties, JdbcDetailsResolver jdbc,
            AnalyticsClassificationClient classifications, PlatformPermissionClient permissions, AnalyticsSessionService sessions) {
        this.properties = properties;
        this.jdbc = jdbc;
        this.classifications = classifications;
        this.permissions = permissions;
        this.sessions = sessions;
    }

    public Decision authorize() {
        if (properties.getPlatformSourceId() == null) {
            return deny("SOURCE_BINDING_REQUIRED", "项目数仓尚未关联平台数据源，请先配置项目数仓的平台数据源标识。");
        }
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return deny("AUTH_REQUIRED", "请登录后查看项目数据。");
        }
        var request = attributes.getRequest();
        var actor = sessions.resolveUser(request).orElse(null);
        if (actor == null || actor.getId() == null || !actor.isActive()
                || actor.getEmail() == null || actor.getEmail().isBlank()) {
            return deny("AUTH_REQUIRED", "当前登录状态不可用，请重新登录后查看项目数据。");
        }
        PlatformContext context = PlatformContext.from(request);
        Integer callerLevel = SecurityLevelCatalog.dataRankOrNull(context.classification());
        if (callerLevel == null) {
            return deny("PERMISSION_DENIED", "当前账号密级未确定，不能查看项目数据。");
        }
        try {
            var details = JsonNodeFactory.instance.objectNode()
                .put("platformDataSourceId", properties.getPlatformSourceId().toString());
            var registered = jdbc.resolve("postgres", details);
            if (!Objects.equals(properties.getUrl(), registered.jdbcUrl())
                    || properties.getUsername() == null
                    || !Objects.equals(properties.getUsername(), registered.username())) {
                return deny("SOURCE_BINDING_MISMATCH", "项目数仓连接与所关联的平台数据源不一致，请核对连接配置。");
            }
            var subjects = classifications.resolveSqlSources(List.of(
                new AnalyticsClassificationClient.SqlSource(properties.getPlatformSourceId(), SOURCES_SQL)));
            if (subjects == null || subjects.size() != 2
                    || subjects.stream().anyMatch(subject -> subject == null || !"ASSET".equals(subject.subjectType())
                        || subject.subjectKey() == null || subject.subjectKey().isBlank())) {
                return deny("SOURCE_NOT_RESOLVED", "项目模型来源尚未完整登记，请同步数据目录并确认来源资产。");
            }
            var classification = classifications.derive("DATA_PRODUCT",
                "project-cockpit:" + properties.getPlatformSourceId(), null, subjects, "dts-analytics:project-cockpit");
            Integer sourceLevel = classification == null ? null
                : SecurityLevelCatalog.dataRankOrNull(classification.effectiveLevel());
            if (sourceLevel == null || (classification.blockers() != null && !classification.blockers().isEmpty())) {
                return deny("SOURCE_CLASSIFICATION_MISSING", "项目模型来源尚未完成定级，请先在数据资产目录确认有效密级。");
            }
            if (callerLevel < sourceLevel) {
                return deny("PERMISSION_DENIED", "当前账号允许查看的最高密级低于项目数据密级。");
            }
            for (var subject : subjects) {
                var policy = permissions.sourceReadPolicy(actor.getEmail(), context.roles(), context.dept(),
                    context.classification(), subject.subjectKey(), classification.effectiveLevel());
                if (policy == null || !policy.authorized()) {
                    return policy != null && "DENIED".equals(policy.status())
                        ? deny("PERMISSION_DENIED", "当前账号无权查看项目来源资产，请申请相应数据权限。")
                        : deny("AUTHORIZATION_UNAVAILABLE", "来源权限暂时无法核验，请稍后重试。");
                }
                if (!policy.predicates().isEmpty() || !policy.maskedColumns().isEmpty()) {
                    return deny("RESTRICTED_SOURCE",
                        "项目来源启用了行过滤或字段脱敏，当前驾驶舱暂不支持该限制，请使用受管分析查询。");
                }
            }
            return new Decision(true, "READY", "来源权限校验通过。");
        } catch (AnalyticsClassificationClient.ClassificationContractException rejected) {
            if (rejected.isSourceClassificationMissing()) {
                return deny("SOURCE_CLASSIFICATION_MISSING", "项目来源尚未完成定级，请先在数据资产目录确认有效密级。");
            }
            if (rejected.isSqlSourceRejected()) {
                return deny("SOURCE_NOT_RESOLVED", "项目模型来源无法识别，请同步数据目录并确认来源资产。");
            }
            return deny("AUTHORIZATION_UNAVAILABLE", "项目来源身份、密级或权限暂时无法核验，请检查来源治理状态后重试。");
        } catch (RuntimeException unavailable) {
            return deny("AUTHORIZATION_UNAVAILABLE", "项目来源身份、密级或权限暂时无法核验，请检查来源治理状态后重试。");
        }
    }

    private Decision deny(String status, String message) {
        return new Decision(false, status, message);
    }

    public record Decision(boolean allowed, String status, String message) {}
}
