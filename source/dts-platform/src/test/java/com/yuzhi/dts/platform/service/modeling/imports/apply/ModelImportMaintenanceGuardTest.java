package com.yuzhi.dts.platform.service.modeling.imports.apply;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.service.modeling.DimensionDefinitionApplicationService;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationMaintenanceService;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.SaveImplementationCommand;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.CreateModelSpecCommand;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.UpdateModelSpecCommand;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.ModelingDbtArtifactImportService;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyCommandCodec.DecodedCandidate;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyPlanContract.Candidate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;

class ModelImportMaintenanceGuardTest {
    @Test
    void aMaintenanceTransferWhileQueuedMustFailBeforeAnyModelWrite() {
        var modelSpecs = mock(ModelSpecApplicationService.class);
        var codec = mock(ModelSpecImportApplyCommandCodec.class);
        var worker = new ModelSpecImportCandidateTransactionWorker(modelSpecs, mock(ModelLifecycleService.class),
            mock(ModelingDbtArtifactImportService.class), codec, mock(ModelSpecImportApplyRepository.class),
            mock(DimensionDefinitionApplicationService.class));
        var maintenance = mock(ModelImplementationMaintenanceService.class, invocation -> {
            if (invocation.getMethod().getName().equals("requireImportMaintenance")) {
                throw new ModelSpecException("MODEL_IMPORT_PREVIEW_STALE", "维护方已变化", ModelSpecException.Kind.CONFLICT);
            }
            return Answers.RETURNS_DEFAULTS.answer(invocation);
        });
        worker.setMaintenance(maintenance);
        when(codec.decode(any(), anyString(), any())).thenReturn(new DecodedCandidate(
            mock(CreateModelSpecCommand.class), mock(UpdateModelSpecCommand.class), mock(SaveImplementationCommand.class), "pjm", List.of()));
        doThrow(new AssertionError("A queued import attempted a model write after maintenance changed"))
            .when(modelSpecs).updateImported(anyString(), anyString(), any(), any(), any(), any());
        Candidate candidate = new Candidate("model.pjm.fact", UUID.randomUUID(), 2, 2, 1, "before", "DRAFT", 1, "impl-before",
            "after", "impl-after", "UPDATE", "DBT_BACKED", "{}", "{}", "{}", "{}", "{}", "{}");
        var execution = new ModelSpecImportCandidateTransactionWorker.Execution("tenant", "actor", UUID.randomUUID(), UUID.randomUUID(),
            0, candidate, "{}", "candidate-key", "candidate-hash", "owner", Set.of());
        assertThatThrownBy(() -> worker.execute(execution)).isInstanceOfSatisfying(ModelSpecException.class,
            error -> org.assertj.core.api.Assertions.assertThat(error.code()).isEqualTo("MODEL_IMPORT_PREVIEW_STALE"));
        verify(modelSpecs, never()).updateImported(anyString(), anyString(), any(), any(), any(), any());
    }
}
