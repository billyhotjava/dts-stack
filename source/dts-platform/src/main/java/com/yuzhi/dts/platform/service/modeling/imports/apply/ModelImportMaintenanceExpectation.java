package com.yuzhi.dts.platform.service.modeling.imports.apply;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationMaintenanceService;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyPlanContract.Candidate;

/** Maintenance facts frozen by the server, never inferred from package-supplied diagnostic codes. */
final class ModelImportMaintenanceExpectation {
    private static final ObjectMapper READER = new ObjectMapper();
    private ModelImportMaintenanceExpectation() {}

    static String expected(Candidate candidate) {
        try {
            var evidence = READER.readTree(candidate.evidenceJson() == null ? "{}" : candidate.evidenceJson());
            String expected = evidence.path("expectedMaintainedBy").asText(ModelImplementationMaintenanceService.OFFLINE_DBT);
            if (!ModelImplementationMaintenanceService.OFFLINE_DBT.equals(expected)
                && !ModelImplementationMaintenanceService.PLATFORM.equals(expected)) {
                throw new IllegalStateException("Invalid frozen maintenance fact");
            }
            return expected;
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalStateException("Invalid frozen maintenance evidence", invalid);
        }
    }
}
