package com.yuzhi.dts.platform.service.modeling.imports;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelOdsStructureSupport;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyPlanContract.Candidate;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageModel;

/**
 * Shared detection for ODS landing templates flowing through preview/apply without creating ModelSpecs (F3/S16/T01).
 */
public final class OdsTemplatePackageImportSupport {

    public static final String EVIDENCE_ODS_TEMPLATE_KEY = "odsTemplate";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private OdsTemplatePackageImportSupport() {}

    public static boolean isOdsTemplateModel(PackageModel model) {
        return ModelOdsStructureSupport.isOdsLandingTemplate(model);
    }

    public static boolean isOdsTemplateCandidate(Candidate candidate) {
        if (candidate == null || candidate.evidenceJson() == null || candidate.evidenceJson().isBlank()) {
            return false;
        }
        try {
            JsonNode node = MAPPER.readTree(candidate.evidenceJson());
            return node.path(EVIDENCE_ODS_TEMPLATE_KEY).asBoolean(false);
        } catch (Exception ignored) {
            return false;
        }
    }
}
