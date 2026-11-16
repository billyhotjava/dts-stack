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
    private final ThreadPoolExecutor executor=mock(ThreadPoolExecutor.class);
    private final UUID model=UUID.randomUUID();
    private final String modelHash="a".repeat(64),implementationHash="b".repeat(64);
    private final ModelNodePreviewService service=new ModelNodePreviewService(models,implementations,mock(ModelSpecSourceValidationPort.class),
        mock(ModelRunInputFactsClient.class),mock(ModelNodePreviewPolicy.class),mock(DbtTargetConnectionFactory.class),mock(ModelRunPlanEstimator.class),
        mock(ModelingIdentityService.class),new ObjectMapper().findAndRegisterModules(),mock(AuditService.class));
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
