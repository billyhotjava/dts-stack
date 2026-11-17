package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelLifecycleRepository;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Budget;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadPoolExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class ModelNodePreviewAdmissionTest {
    private final ModelSpecApplicationService models=mock(ModelSpecApplicationService.class);
    private final ModelLifecycleRepository implementations=mock(ModelLifecycleRepository.class);
    private final ModelReferenceCodeSnapshotService references=mock(ModelReferenceCodeSnapshotService.class);
    private final ModelRunInputFactsClient facts=mock(ModelRunInputFactsClient.class);
    private final ModelNodePreviewPolicy policy=mock(ModelNodePreviewPolicy.class);
    private final AuditService audit=mock(AuditService.class);
    private final ThreadPoolExecutor executor=mock(ThreadPoolExecutor.class);
    private final UUID model=UUID.randomUUID();
    private final String modelHash="a".repeat(64),implementationHash="b".repeat(64);
    private final ModelNodePreviewService service=new ModelNodePreviewService(models,implementations,mock(ModelSpecSourceValidationPort.class),
        facts,policy,mock(DbtTargetConnectionFactory.class),mock(ModelRunPlanEstimator.class),
        mock(ModelingIdentityService.class),new ObjectMapper().findAndRegisterModules(),audit);
    @AfterEach void close() { service.close(); }

    @Test void anUnselectedBrokenMappingBranchCannotBlockAnOtherwiseValidSourcePreview() {
        prepare();
        var result=service.submit("t","operator","dept-a",model,request("source"));
        assertThat(result.status()).isEqualTo("QUEUED");assertThat(result.rows()).isEmpty();
        verify(executor).execute(any(Runnable.class));verifyNoInteractions(references);
        verify(models,only()).get("t",model);
    }
    @Test void theSameInvalidMappingMustBeRejectedWhenItIsActuallySelected() {
        prepare();
        assertThatThrownBy(()->service.submit("t","operator","dept-a",model,request("mapping")))
            .isInstanceOf(ModelingDbtCompiler.CompileException.class);
        verify(executor,never()).execute(any(Runnable.class));
    }

    @Test void repeatedGetCallsRecordTerminalAuditOnlyOnceAndThrottleRemoteFactRechecks() throws Exception {
        prepare();
        UUID sourceBindingId = UUID.randomUUID();
        var batch = new ModelRunPlanContract.SourceBatch(sourceBindingId, "v1", 7L, "b-1", 11L, null);
        var fact = new ModelRunPlanContract.InputFact(sourceBindingId, "v1", 7L, 11L, "b-1", 5L,
            "ods", "payments", UUID.randomUUID().toString(), null, java.time.Instant.now(),
            ModelRunPlanContract.InputCoverage.UNSPECIFIED, null);
        when(facts.read(batch, "prod")).thenReturn(fact);

        var req = new ModelNodePreviewService.Request(2, modelHash, 4, implementationHash,
            request("source").pipeline(), "source", List.of(batch),
            new Budget(100, 100, BigDecimal.valueOf(1000), 20, 1), 10, 10, "prod");
        var submitted = service.submit("t", "operator", "dept-a", model, req);
        clearInvocations(audit, facts);

        @SuppressWarnings("unchecked")
        var handles = (Map<UUID, Object>) ReflectionTestUtils.getField(service, "handles");
        Object handle = handles.get(submitted.previewId());
        @SuppressWarnings("unchecked")
        var inputs = (List<ModelRunPlanContract.InputFact>) ReflectionTestUtils.getField(handle, "inputs");
        inputs.add(fact);
        @SuppressWarnings("unchecked")
        var sourceFields = (Map<UUID, List<PhysicalRelationInspector.PhysicalColumn>>) ReflectionTestUtils.getField(handle, "sourceFields");
        sourceFields.put(sourceBindingId, List.of());
        ReflectionTestUtils.setField(handle, "status", "SUCCEEDED");
        ReflectionTestUtils.setField(handle, "rows", List.of(Map.of("code", "A")));
        ReflectionTestUtils.setField(handle, "terminal", true);

        var first = service.get("t", "operator", model, submitted.previewId());
        var second = service.get("t", "operator", model, submitted.previewId());
        var third = service.get("t", "operator", model, submitted.previewId());

        assertThat(first.rows()).hasSize(1);
        assertThat(second.rows()).hasSize(1);
        assertThat(third.rows()).hasSize(1);
        verify(audit, times(1)).auditActionStrict(eq("MODELING_PHYSICAL_PREVIEW"), any(), eq(model.toString()), any());
        verify(facts, times(1)).read(batch, "prod");
        verify(policy, times(3)).require(eq(fact), anyList(), eq("operator"), eq("dept-a"));
    }
    @Test void failedTerminalAuditCannotReleaseCachedRowsAndIsRetriedOnTheNextRead() {
        UUID preview = terminalPreview();
        doThrow(new IllegalStateException("audit unavailable")).doReturn(null).when(audit)
            .auditActionStrict(eq("MODELING_PHYSICAL_PREVIEW"), any(), eq(model.toString()), any());
        assertThatThrownBy(() -> service.get("t", "operator", model, preview))
            .isInstanceOf(IllegalStateException.class).hasMessage("audit unavailable");
        assertThat(service.get("t", "operator", model, preview).rows()).hasSize(1);
        assertThat(service.get("t", "operator", model, preview).rows()).hasSize(1);
        verify(audit, times(2)).auditActionStrict(eq("MODELING_PHYSICAL_PREVIEW"), any(), eq(model.toString()), any());
    }

    @Test void concurrentReadersWaitForStrictAuditAndRetryAfterTheFirstAttemptFails() throws Exception {
        UUID preview = terminalPreview();
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(invocation -> {
            if (calls.incrementAndGet() == 1) {
                entered.countDown();
                if (!release.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("audit latch timed out");
                throw new IllegalStateException("audit unavailable");
            }
            return null;
        }).when(audit).auditActionStrict(eq("MODELING_PHYSICAL_PREVIEW"), any(), eq(model.toString()), any());
        try (var readers = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = readers.submit(() -> service.get("t", "operator", model, preview));
            try {
                assertThat(entered.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                var second = readers.submit(() -> service.get("t", "operator", model, preview));
                assertThatThrownBy(() -> second.get(200, java.util.concurrent.TimeUnit.MILLISECONDS))
                    .isInstanceOf(java.util.concurrent.TimeoutException.class);
                release.countDown();
                assertThatThrownBy(() -> first.get(5, java.util.concurrent.TimeUnit.SECONDS))
                    .isInstanceOf(java.util.concurrent.ExecutionException.class).hasCauseInstanceOf(IllegalStateException.class);
                assertThat(second.get(5, java.util.concurrent.TimeUnit.SECONDS).rows()).hasSize(1);
                assertThat(calls.get()).isEqualTo(2);
            } finally { release.countDown(); }
        }
    }

    @Test void dynamicMaskingOnFailedDiagnosticPreviewClearsBadRowSamplesAtomically() throws Exception {
        prepare();
        UUID sourceBindingId = UUID.randomUUID();
        var batch = new ModelRunPlanContract.SourceBatch(sourceBindingId, "v1", 7L, "b-1", 11L, null);
        var fact = new ModelRunPlanContract.InputFact(sourceBindingId, "v1", 7L, 11L, "b-1", 5L,
            "ods", "payments", UUID.randomUUID().toString(), null, java.time.Instant.now(),
            ModelRunPlanContract.InputCoverage.UNSPECIFIED, null);
        when(facts.read(batch, "prod")).thenReturn(fact);
        when(policy.require(eq(fact), anyList(), eq("operator"), eq("dept-a"))).thenReturn(true);

        var req = new ModelNodePreviewService.Request(2, modelHash, 4, implementationHash,
            request("source").pipeline(), "source", List.of(batch),
            new Budget(100, 100, BigDecimal.valueOf(1000), 20, 1), 10, 10, "prod");
        var submitted = service.submit("t", "operator", "dept-a", model, req);

        @SuppressWarnings("unchecked")
        var handles = (Map<UUID, Object>) ReflectionTestUtils.getField(service, "handles");
        Object handle = handles.get(submitted.previewId());
        @SuppressWarnings("unchecked")
        var inputs = (List<ModelRunPlanContract.InputFact>) ReflectionTestUtils.getField(handle, "inputs");
        inputs.add(fact);
        @SuppressWarnings("unchecked")
        var sourceFields = (Map<UUID, List<PhysicalRelationInspector.PhysicalColumn>>) ReflectionTestUtils.getField(handle, "sourceFields");
        sourceFields.put(sourceBindingId, List.of());
        ReflectionTestUtils.setField(handle, "status", "FAILED");
        ReflectionTestUtils.setField(handle, "badRows", List.of(
            new ModelNodePreviewDiagnostics.BadRow("source", "amount", "DTS_PARSE_DECIMAL_INVALID", List.of(Map.of("raw", "secret")))));
        ReflectionTestUtils.setField(handle, "terminal", true);

        var viewed = service.get("t", "operator", model, submitted.previewId());
        assertThat(viewed.masked()).isTrue();
        assertThat(viewed.badRows()).singleElement().satisfies(badRow -> assertThat(badRow.sourceRows()).isEmpty());
    }

    private UUID terminalPreview() {
        prepare();
        var submitted = service.submit("t", "operator", "dept-a", model, request("source"));
        @SuppressWarnings("unchecked")
        var handles = (Map<UUID, Object>) ReflectionTestUtils.getField(service, "handles");
        Object handle = handles.get(submitted.previewId());
        ReflectionTestUtils.setField(handle, "status", "SUCCEEDED");
        ReflectionTestUtils.setField(handle, "rows", List.of(Map.of("code", "A")));
        ReflectionTestUtils.setField(handle, "terminal", true);
        clearInvocations(audit);
        return submitted.previewId();
    }

    private void prepare() {
        ReflectionTestUtils.setField(service,"executor",executor);ReflectionTestUtils.setField(service,"referenceCodeSnapshots",references);
        var owner=mock(ModelSpecContract.ModelSpecView.class);when(owner.revision()).thenReturn(2);when(owner.checksum()).thenReturn(modelHash);
        when(models.get("t",model)).thenReturn(owner);
        when(implementations.findImplementation("t",model)).thenReturn(Optional.of(new ImplementationView(UUID.randomUUID(),model,UUID.randomUUID(),2,modelHash,
            ModelSpecContract.ImplementationMode.DESIGNER_GENERATED,"dts","model.dts.payments","ACTIVE",4,implementationHash,InputMode.PHYSICAL_ASSET,
            List.of(new PhysicalAssetInput(UUID.randomUUID(),"v1")),List.of(),Map.of(),"table")));
    }
    private ModelNodePreviewService.Request request(String step) {
        Object broken=ModelTextCleaningCompilationTest.call("MAP_REFERENCE_CODE",ModelTextCleaningCompilationTest.input(),ModelTextCleaningCompilationTest.literal("{\"invalid\":true}"));
        Object pipeline=Map.of("version",1,"output","mapping","nodes",List.of(
            Map.of("id","source","kind","SOURCE","inputs",List.of(),"config",Map.of("inputIndex",0,"fields",List.of(Map.of("name","code","sourceField","raw_code","dataType","text")))),
            Map.of("id","mapping","kind","MAP","inputs",List.of("source"),"config",Map.of("fields",List.of(Map.of("name","code","sourceField","code","dataType","text","expression",broken))))));
        return new ModelNodePreviewService.Request(2,modelHash,4,implementationHash,pipeline,step,List.of(),new Budget(100,100,BigDecimal.valueOf(1000),20,1),10,10,"prod");
    }
}
