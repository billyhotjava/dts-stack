package com.yuzhi.dts.analytics.service.projectcockpit;

import org.springframework.stereotype.Component;

/** Reports the model source used by this version; the retired topic API is not a dependency. */
@Component
public class ProjectCockpitTopicBindingGateway {
    private final ProjectCockpitWarehouseGateway warehouse;

    public ProjectCockpitTopicBindingGateway(ProjectCockpitWarehouseGateway warehouse) {
        this.warehouse = warehouse;
    }

    public TopicBindingState currentProjectManagementState() {
        var source = warehouse.currentSourceState();
        String label = switch (source.status()) {
            case "READY" -> "已配置";
            case "DISABLED" -> "未配置";
            case "MODEL_NOT_INSTALLED" -> "待安装";
            case "SOURCE_BINDING_REQUIRED" -> "待关联";
            default -> "读取失败";
        };
        return new TopicBindingState("READY".equals(source.status()), label,
            "项目管理模型", "项目节点", "public", "biz_dwd_project_node_v2", source.message());
    }

    public record TopicBindingState(
            boolean bound, String status, String sourceName, String logicalTableName,
            String schemaName, String tableName, String message) {}
}
