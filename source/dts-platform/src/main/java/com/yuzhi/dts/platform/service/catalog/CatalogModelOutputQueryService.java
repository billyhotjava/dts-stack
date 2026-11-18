package com.yuzhi.dts.platform.service.catalog;

import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.service.modeling.ModelCatalogOutputEvidenceService;
import com.yuzhi.dts.platform.service.modeling.ModelCatalogOutputEvidenceService.LegacyRegistration;
import com.yuzhi.dts.platform.service.modeling.ModelCatalogOutputEvidenceService.RegistrationTask;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Catalog owns the registered asset identity, given the model's verified physical output. */
@Service
public class CatalogModelOutputQueryService {
    private final ModelCatalogOutputEvidenceService outputs;
    private final CatalogDatasetRepository datasets;

    public CatalogModelOutputQueryService(ModelCatalogOutputEvidenceService outputs, CatalogDatasetRepository datasets) {
        this.outputs = outputs;
        this.datasets = datasets;
    }

    public View current(String tenant, String actor, UUID modelId, String environment, UUID candidateHint) {
        var evidence = outputs.current(tenant, actor, modelId, environment, candidateHint);
        var target = evidence.target();
        CatalogPhysicalLocator locator = target == null ? null
            : new CatalogPhysicalLocator(target.dataSourceId(), target.schemaName(), target.identifier());
        UUID datasetId = locator == null ? null : datasets.findUniqueByPhysicalLocator(
                locator.sourceId(), locator.schemaName(), locator.tableName())
            .filter(dataset -> locator.sourceId().equals(dataset.getSourceId()))
            .map(CatalogDataset::getId).orElse(null);
        OutputState state;
        if (!evidence.verified()) state = OutputState.UNVERIFIED;
        else if (locator == null) state = OutputState.IDENTITY_UNAVAILABLE;
        else state = datasetId == null ? OutputState.UNREGISTERED : OutputState.REGISTERED;

        return new View(evidence.modelSpecId(), evidence.modelRevision(), evidence.modelChecksum(), evidence.modelName(),
            evidence.sourceModel(), evidence.environment(), state, locator == null ? null : locator.schemaName() + "." + locator.tableName(),
            datasetId, evidence.task(), datasetId == null ? evidence.registration() : null);
    }

    public enum OutputState { UNVERIFIED, IDENTITY_UNAVAILABLE, UNREGISTERED, REGISTERED }
    public record View(UUID modelSpecId, int modelRevision, String modelChecksum, String modelName, boolean sourceModel,
        String environment, OutputState state, String relation, UUID datasetId, RegistrationTask task,
        LegacyRegistration registration) {}
}
