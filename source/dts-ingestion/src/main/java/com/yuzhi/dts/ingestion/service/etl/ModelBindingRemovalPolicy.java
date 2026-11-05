package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.ingestion.config.IngestionProperties;
import com.yuzhi.dts.ingestion.config.IngestionProperties.ModelBinding.Removal;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * S10DC-237: decides whether an edit may drop a task's model binding (switch to "新建目标表").
 * Archiving a model never looks at tasks; this is where the task side reacts to it. The rule is set by
 * {@code dts.ingestion.model-binding.removal} so it can be tightened once model governance settles.
 */
@Component
public class ModelBindingRemovalPolicy {
    private static final Logger LOG = LoggerFactory.getLogger(ModelBindingRemovalPolicy.class);
    static final String CODE = "MODEL_INGESTION_TARGET_BINDING_REQUIRED";

    private final IngestionProperties properties;
    private final PlatformInfraClient platform;

    public ModelBindingRemovalPolicy(IngestionProperties properties, PlatformInfraClient platform) {
        this.properties = properties;
        this.platform = platform;
    }

    /** Throws 409 when the binding of {@code existing} must stay; returns quietly when it may be dropped. */
    public void requireRemovable(IngestionTask existing) {
        IngestionProperties.ModelBinding config = properties.getModelBinding();
        Removal removal = config.getRemoval();
        if (removal == Removal.ALWAYS) return;
        if (removal == Removal.NEVER) {
            throw refused("该任务已关联模型表，不能改为新建目标表；如需更换，请改选其他模型表");
        }
        JsonNode target = existing.getDestinationConfig() == null ? null : existing.getDestinationConfig().get("modelTarget");
        if (target == null || !target.isObject()) return; // nothing usable is bound; letting it go cannot hide a model
        try {
            platform.validateModelIngestionTarget(target);
        } catch (PlatformInfraClient.ModelTargetRejectedException rejected) {
            if (removableCode(rejected.code())) {
                LOG.info("Model binding of ingestion task {} released: platform reported {}", existing.getId(), rejected.code());
                return;
            }
            throw refused("该任务关联的模型表仍需保留（" + rejected.reason() + "）；请改选其他模型表，或先处理模型后再改为新建目标表");
        } catch (RuntimeException unavailable) {
            LOG.warn("Model binding of ingestion task {} kept: platform check failed: {}", existing.getId(), unavailable.getMessage());
            throw refused("暂时无法向平台核对关联的模型状态，请稍后重试；也可以改选其他模型表");
        }
        throw refused("该任务关联的模型仍在使用，不能改为新建目标表；模型归档后才可以解除关联，或改选其他模型表");
    }

    private boolean removableCode(String code) {
        if (code == null) return false;
        for (String allowed : properties.getModelBinding().getRemovableCodes()) {
            if (allowed != null && code.equals(allowed.trim().toUpperCase(Locale.ROOT))) return true;
        }
        return false;
    }

    private static ResponseStatusException refused(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, CODE + "：" + message);
    }
}
