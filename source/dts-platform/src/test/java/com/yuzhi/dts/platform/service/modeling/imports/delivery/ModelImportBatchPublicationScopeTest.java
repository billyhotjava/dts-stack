package com.yuzhi.dts.platform.service.modeling.imports.delivery;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecSnapshotCodec;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

class ModelImportBatchPublicationScopeTest {
    private final UUID model = UUID.randomUUID(), upstream = UUID.randomUUID();
    private final ModelSpecRepository models = mock(ModelSpecRepository.class);
    private final ModelSpecSnapshotCodec codec = mock(ModelSpecSnapshotCodec.class);
    private final ModelImportBatchPublicationScope scope = new ModelImportBatchPublicationScope(
        mock(JdbcTemplate.class), new ObjectMapper(), models, codec);
    private final CandidateView candidate = mock(CandidateView.class);
    private final ModelSpecView view = mock(ModelSpecView.class);

    @BeforeEach void setUp() {
        var entry = mock(EntryView.class);
        when(entry.modelSpecId()).thenReturn(model); when(entry.revision()).thenReturn(3); when(entry.checksum()).thenReturn("checksum");
        when(candidate.tenantId()).thenReturn("t"); when(candidate.entries()).thenReturn(List.of(entry));
        var stored = mock(ModelSpecRepository.StoredModelSpec.class); when(stored.currentSnapshot()).thenReturn("snapshot");
        when(models.findCurrent("t", model)).thenReturn(Optional.of(stored)); when(codec.readView("snapshot")).thenReturn(view);
        when(view.revision()).thenReturn(3); when(view.checksum()).thenReturn("checksum");
        when(view.dependsOn()).thenReturn(List.of()); when(view.dimensionRefs()).thenReturn(List.of());
    }
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void excludesNeitherARequiredUpstreamModelNorARequiredDimension(boolean dimension) {
        var dependency = mock(ModelRevisionRef.class); when(dependency.modelSpecId()).thenReturn(upstream);
        if (dimension) when(view.dimensionRefs()).thenReturn(List.of(dependency));
        else when(view.dependsOn()).thenReturn(List.of(dependency));
        assertThatThrownBy(() -> scope.requireDependencyClosure(candidate, Set.of(upstream))).hasMessageContaining("依赖被剔除");
    }
    @Test void retainedModelsMustStillMatchTheirSubmittedRevisionAndChecksum() {
        when(view.revision()).thenReturn(4);
        assertThatThrownBy(() -> scope.requireDependencyClosure(candidate, Set.of())).hasMessageContaining("提交后已修改");
    }
    @Test void excludingTheChangedModelAllowsTheRestOfTheBatchToBeReviewed() {
        scope.requireDependencyClosure(candidate, Set.of(model));
        verifyNoInteractions(models, codec);
    }
}
