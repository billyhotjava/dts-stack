package com.yuzhi.dts.platform.service.modeling;

import java.util.Collection;
import java.util.Set;
import java.util.UUID;

/** Authorization port for maintaining a warehouse plan from the modeling boundary. */
public interface ModelSpecPlanWriteAccessPort extends ModelSpecWriteAccessPort {
    boolean canMaintain(String tenantId, UUID planId, String actorId);

    /**
     * The models whose tables this actor may write through an ingestion task. Using a model table is not editing the
     * model, so this ignores plan stage and edit locks. Implementations that do not decide it allow nothing.
     */
    default Set<UUID> ingestionBindable(String tenantId, Collection<UUID> modelIds, String actorId) {
        return Set.of();
    }
}
