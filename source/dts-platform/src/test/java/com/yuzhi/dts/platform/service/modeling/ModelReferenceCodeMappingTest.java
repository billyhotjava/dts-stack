package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelLifecycleRepository;
import com.yuzhi.dts.platform.service.governance.ReferenceCodeService;
import com.yuzhi.dts.platform.service.governance.ReferenceCodeService.ModelingMappingSnapshot;
import com.yuzhi.dts.platform.service.governance.ReferenceCodeService.ModelingMappingValue;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelReferenceCodeMappingTest {
    private final ObjectMapper json=new ObjectMapper();
    static ModelReferenceCodeMapping.Snapshot snapshot() {
        return ModelReferenceCodeMapping.snapshot(new ModelingMappingSnapshot("type-1","PAYMENT_CATEGORY","v2","source-a",
            List.of(new ModelingMappingValue("A","001"),new ModelingMappingValue("B","010"))));
    }
    static String rule(String unmatched,String missing) throws Exception {
        return new ObjectMapper().writeValueAsString(new ModelReferenceCodeMapping.Rule(snapshot(),unmatched,missing));
    }
    static Map<String,Object> settings(String unmatched,String missing) throws Exception {
        return Map.of("fieldExpressions",ModelTextCleaningCompilationTest.cleaning(ModelTextCleaningCompilationTest.call(
            "MAP_REFERENCE_CODE",ModelTextCleaningCompilationTest.input(),ModelTextCleaningCompilationTest.literal(rule(unmatched,missing)))));
    }

    @Test void immutableMappingsRetainLeadingZeroCodesAndRejectTamperingOrNarrowNumericTargets() throws Exception {
        String rule=rule("FAIL","FAIL");
        assertThat(ModelReferenceCodeMapping.read(rule).snapshot().values()).extracting(ModelReferenceCodeMapping.Value::standardCode).containsExactly("001","010");
        String sql=ModelReferenceCodeMapping.render("source_value",rule,"varchar(3)");
        assertThat(sql).contains("'001'","'010'").doesNotContain("from std_");
        assertThatThrownBy(()->ModelReferenceCodeMapping.render("source_value",rule,"integer")).hasMessageContaining("TARGET_TEXT_REQUIRED");
        assertThatThrownBy(()->ModelReferenceCodeMapping.render("source_value",rule,"varchar(2)")).hasMessageContaining("TARGET_LENGTH");
        var changed=json.readTree(rule);((com.fasterxml.jackson.databind.node.ObjectNode)changed.path("snapshot").path("values").get(0)).put("standardCode","999");
        assertThatThrownBy(()->ModelReferenceCodeMapping.read(changed.toString())).hasMessageContaining("CHECKSUM");
    }
    @Test void aSnapshotAlreadySavedInThisModelDoesNotFollowTheCurrentGovernanceDirectory() throws Exception {
        var governance=mock(ReferenceCodeService.class);var models=mock(ModelSpecApplicationService.class);var repository=mock(ModelLifecycleRepository.class);
        UUID model=UUID.randomUUID();var saved=snapshot();
        when(repository.savedReferenceCodeSnapshots("t",model,Set.of(saved.checksum()))).thenReturn(Set.of(saved.checksum()));
        new ModelReferenceCodeSnapshotService(governance,models,repository).require("t",model,settings("FAIL","NULL"));
        verifyNoInteractions(governance);
        verify(repository).savedReferenceCodeSnapshots("t",model,Set.of(saved.checksum()));
    }
    @Test void malformedOrAmbiguousSourceCodesCannotEnterTheSqlRenderer() throws Exception {
        var document=json.readTree(rule("FAIL","NULL"));
        var rows=(com.fasterxml.jackson.databind.node.ArrayNode)document.path("snapshot").path("values");
        rows.add(rows.get(0).deepCopy());
        assertThatThrownBy(()->ModelReferenceCodeMapping.read(document.toString())).hasMessageContaining("KEY_CONFLICT");
        assertThatThrownBy(()->ModelReferenceCodeMapping.read(rule("UNKNOWN","NULL"))).hasMessageContaining("POLICY");
    }
    @Test void aNewSnapshotMustStillMatchGovernanceUnderTheAuthenticatedDepartment() throws Exception {
        var governance=mock(ReferenceCodeService.class);var models=mock(ModelSpecApplicationService.class);var repository=mock(ModelLifecycleRepository.class);
        UUID model=UUID.randomUUID();
        when(repository.savedReferenceCodeSnapshots(anyString(),any(),anySet())).thenReturn(Set.of());
        var changed=new ModelingMappingSnapshot("type-1","PAYMENT_CATEGORY","v3","source-a",List.of(new ModelingMappingValue("A","099")));
        when(governance.modelingMapping("type-1","source-a","dept-a")).thenReturn(changed);
        var actor=mock(com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser.class);
        when(actor.deptCode()).thenReturn("dept-a");
        try(var identity=mockStatic(com.yuzhi.dts.platform.security.modeling.ModelingIdentity.class)) {
            identity.when(com.yuzhi.dts.platform.security.modeling.ModelingIdentity::current).thenReturn(actor);
            var settings=settings("FAIL","NULL");
            assertThatThrownBy(()->new ModelReferenceCodeSnapshotService(governance,models,repository).require("t",model,settings))
                .isInstanceOf(ModelSpecException.class).extracting("code").isEqualTo("MODEL_REFERENCE_CODE_CHANGED");
            verify(governance).modelingMapping("type-1","source-a","dept-a");
        }
    }
}
