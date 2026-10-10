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

    // Limits enforced by QualityWorkflowOrchestrator.startPinnedModelQuality and the gov_quality_* columns.
    private static final int MAX_IDEMPOTENCY_KEY = 160;
    private static final int MAX_SOURCE_REF = 128;
    private static final int MAX_MULTI_RULE_SOURCE_REF = 125;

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
