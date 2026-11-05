package com.yuzhi.dts.platform.service.modeling.imports.preview;

import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.OrgNode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Department names for import messages. The lookup is best effort: preview runs in a background worker, so it uses
 * the service-authorized org tree, caches it briefly, and falls back to the department code when the directory is
 * unavailable. A missing name never fails a preview.
 */
@Component
public class ModelImportDepartmentNames {

    private static final Logger LOG = LoggerFactory.getLogger(ModelImportDepartmentNames.class);
    private static final Duration TTL = Duration.ofMinutes(5);

    private final AdminDirectoryGateway directory;
    private final Clock clock;
    private volatile Map<String, String> names = Map.of();
    private volatile Instant loadedAt = Instant.EPOCH;

    @org.springframework.beans.factory.annotation.Autowired
    public ModelImportDepartmentNames(AdminDirectoryGateway directory) {
        this(directory, Clock.systemUTC());
    }

    ModelImportDepartmentNames(AdminDirectoryGateway directory, Clock clock) {
        this.directory = directory;
        this.clock = clock;
    }

    /** The department's name, or its code when the name is unknown; "其他部门" when even the code is missing. */
    public String label(String departmentCode) {
        if (!StringUtils.hasText(departmentCode)) return "其他部门";
        String name = names().get(departmentCode.trim());
        return StringUtils.hasText(name) ? name : "部门 " + departmentCode.trim();
    }

    private Map<String, String> names() {
        Instant now = clock.instant();
        if (now.isBefore(loadedAt.plus(TTL))) return names;
        synchronized (this) {
            if (now.isBefore(loadedAt.plus(TTL))) return names;
            Map<String, String> next = new HashMap<>();
            try {
                collect(directory.fetchOrgTreeReadOnly(), next);
            } catch (RuntimeException exception) {
                LOG.debug("Department names are unavailable for import messages: {}", exception.getMessage());
            }
            if (!next.isEmpty()) names = Map.copyOf(next);
            loadedAt = now;
            return names;
        }
    }

    private static void collect(List<OrgNode> nodes, Map<String, String> result) {
        if (nodes == null) return;
        for (OrgNode node : nodes) {
            if (node == null) continue;
            if (StringUtils.hasText(node.getDeptCode()) && StringUtils.hasText(node.getName())) {
                result.putIfAbsent(node.getDeptCode().trim(), node.getName().trim());
            }
            collect(node.getChildren(), result);
        }
    }
}
