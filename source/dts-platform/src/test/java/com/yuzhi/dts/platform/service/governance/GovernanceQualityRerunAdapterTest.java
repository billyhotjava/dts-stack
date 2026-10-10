package com.yuzhi.dts.platform.service.governance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.repository.governance.GovQualityRunRepository;
import com.yuzhi.dts.platform.service.governance.dto.QualityRunDto;
import com.yuzhi.dts.platform.service.governance.dto.QualityWorkflowRunDto;
import com.yuzhi.dts.platform.service.modeling.QualityEvidencePort.QualityEvidence;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class GovernanceQualityRerunAdapterTest {

    private static final int MAX_IDEMPOTENCY_KEY = QualityRunKeyLimits.MAX_IDEMPOTENCY_KEY_LENGTH;
    private static final int MAX_SOURCE_REF = QualityRunKeyLimits.MAX_TRIGGER_REF_LENGTH;
    private static final int MAX_MULTI_RULE_SOURCE_REF = QualityRunKeyLimits.MAX_MULTI_RULE_TRIGGER_REF_LENGTH;

    private final QualityWorkflowOrchestrator workflows = mock(QualityWorkflowOrchestrator.class);
    private final GovernanceQualityRerunAdapter adapter = new GovernanceQualityRerunAdapter(
        workflows,
        mock(GovQualityRunRepository.class)
    );

    @Test
    void perAssetWorkflowKeysFitOrchestratorLimitsAndKeepReplayPrefix() {
        UUID candidateId = UUID.randomUUID();
        when(workflows.startPinnedModelQuality(anyList(), anyString(), anyString(), anyString(), anyString()))
            .thenAnswer(invocation -> workflow(((List<?>) invocation.getArgument(0)).size()));

        adapter.rerun(
            candidateId,
            "quality-run-1:governance",
            "xiezm",
            "1153",
            List.of(
                evidence("dataset:postgres:dts:public:ods_project_detail:ods_project_detail"),
                evidence("dataset:postgres:dts:public:ods_project_detail:ods_project_detail"),
                evidence("dataset:postgres:dts:public:dwd_project_detail:dwd_project_detail")
            )
        );

        ArgumentCaptor<List<PinnedQualityBinding>> pins = pinsCaptor();
        ArgumentCaptor<String> sourceRefs = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        verify(workflows, times(2)).startPinnedModelQuality(
            pins.capture(), eq("xiezm"), eq("1153"), sourceRefs.capture(), keys.capture()
        );
        String prefix = "mcq:" + candidateId + ":";
        for (int index = 0; index < 2; index++) {
            String sourceRef = sourceRefs.getAllValues().get(index);
            String key = keys.getAllValues().get(index);
            assertThat(key).isEqualTo(sourceRef).startsWith(prefix).hasSizeLessThanOrEqualTo(MAX_IDEMPOTENCY_KEY);
            assertThat(sourceRef).hasSizeLessThanOrEqualTo(MAX_SOURCE_REF);
            if (pins.getAllValues().get(index).size() > 1) {
                assertThat(sourceRef).hasSizeLessThanOrEqualTo(MAX_MULTI_RULE_SOURCE_REF);
            }
        }
        assertThat(keys.getAllValues()).doesNotHaveDuplicates();
        assertThat(keys.getAllValues().get(0).substring(0, 106)).isEqualTo(keys.getAllValues().get(1).substring(0, 106));
    }

    @Test
    void realOrchestratorAcceptsTheGeneratedKeysForSingleAndMultiRuleWorkflows() {
        // The orchestrator validates key lengths before touching storage; with empty repositories the first
        // failure it can reach afterwards is the missing binding, never "幂等标识无效"/"来源标识过长".
        QualityWorkflowOrchestrator orchestrator = new QualityWorkflowOrchestrator(
            mock(com.yuzhi.dts.platform.repository.governance.GovQualityWorkflowRunRepository.class),
            mock(com.yuzhi.dts.platform.repository.governance.GovRuleBindingRepository.class),
            mock(QualityRunService.class),
            mock(QualityDatasetReadGuard.class),
            mock(DefaultLakeDatasetGuard.class),
            mock(QualityAuditRecorder.class)
        );
        GovernanceQualityRerunAdapter real = new GovernanceQualityRerunAdapter(orchestrator, mock(GovQualityRunRepository.class));
        String asset = "dataset:postgres:dts:public:ods_project_detail:ods_project_detail";

        for (List<QualityEvidence> scope : List.of(List.of(evidence(asset)), List.of(evidence(asset), evidence(asset)))) {
            org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> real.rerun(UUID.randomUUID(), "x".repeat(300), "xiezm", "1153", scope))
                .isInstanceOf(jakarta.persistence.EntityNotFoundException.class)
                .hasMessageContaining("模型质量规则绑定不存在");
        }
    }

    @Test
    void workflowKeyRejectsPrefixesThatLeaveTooLittleRoomForTheAssetDigest() {
        String prefix = "p".repeat(QualityRunKeyLimits.MAX_MULTI_RULE_TRIGGER_REF_LENGTH - 15);

        org.assertj.core.api.Assertions
            .assertThatThrownBy(() -> GovernanceQualityRerunAdapter.workflowKey(prefix, "dataset:a"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("asset digest");
        assertThat(GovernanceQualityRerunAdapter.workflowKey("p".repeat(16), "dataset:a")).hasSize(16 + 64);
    }

    @Test
    void sameCommandAndAssetProduceTheSameWorkflowKey() {
        UUID candidateId = UUID.randomUUID();
        when(workflows.startPinnedModelQuality(anyList(), anyString(), anyString(), anyString(), anyString()))
            .thenAnswer(invocation -> workflow(((List<?>) invocation.getArgument(0)).size()));
        QualityEvidence item = evidence("dataset:postgres:dts:public:ods_project_detail:ods_project_detail");

        adapter.rerun(candidateId, "quality-run-1:governance", "xiezm", "1153", List.of(item));
        adapter.rerun(candidateId, "quality-run-1:governance", "xiezm", "1153", List.of(item));

        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        verify(workflows, times(2)).startPinnedModelQuality(anyList(), anyString(), anyString(), anyString(), keys.capture());
        assertThat(keys.getAllValues().get(0)).isEqualTo(keys.getAllValues().get(1));
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private static ArgumentCaptor<List<PinnedQualityBinding>> pinsCaptor() {
        return (ArgumentCaptor) ArgumentCaptor.forClass(List.class);
    }

    private static QualityEvidence evidence(String assetKey) {
        return new QualityEvidence(
            assetKey,
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            null,
            "MISSING",
            null,
            "0".repeat(64),
            List.of("EXPIRED")
        );
    }

    private static QualityWorkflowRunDto workflow(int runCount) {
        List<QualityRunDto> runs = java.util.stream.IntStream.range(0, runCount).mapToObj(index -> {
            QualityRunDto run = new QualityRunDto();
            run.setId(UUID.randomUUID());
            run.setRuleId(UUID.randomUUID());
            run.setRuleVersionId(UUID.randomUUID());
            run.setBindingId(UUID.randomUUID());
            run.setStatus("QUEUED");
            return run;
        }).toList();
        return new QualityWorkflowRunDto(
            UUID.randomUUID(), null, UUID.randomUUID(), null, null, 1, 0, 0, "MODEL_RELEASE", "ref", "RUNNING",
            runCount, 0, 0, 0, 0, null, null, null, null, null, null, null, "xiezm", runs
        );
    }
}
