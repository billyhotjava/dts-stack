package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.domain.modeling.DataStandardStatus;
import com.yuzhi.dts.platform.domain.modeling.MetadataStandard;
import com.yuzhi.dts.platform.domain.modeling.MetadataStandardVersion;
import com.yuzhi.dts.platform.repository.modeling.MetadataStandardRepository;
import com.yuzhi.dts.platform.repository.modeling.MetadataStandardVersionRepository;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class MetadataStandardServiceTest {

    @Test
    void incrementsTheOwnerVersionWhenAnExistingDataElementChanges() {
        UUID id = UUID.fromString("70000000-0000-0000-0000-000000000001");
        MetadataStandardRepository repository = mock(MetadataStandardRepository.class);
        MetadataStandard entity = new MetadataStandard();
        entity.setId(id);
        entity.setVersion(3);
        when(repository.findById(id)).thenReturn(Optional.of(entity));
        when(repository.save(any(MetadataStandard.class))).thenAnswer(invocation -> invocation.getArgument(0));
        MetadataStandardUpsertRequest request = mock(MetadataStandardUpsertRequest.class);

        var result = new MetadataStandardService(repository, mock(ModelingAssetReferenceService.class)).update(id, request);

        assertThat(result.getVersion()).isEqualTo(4);
        assertThat(entity.getVersion()).isEqualTo(4);
    }

    @Test
    void resolvesOnlyTheBoundedReferencedStandardElements() {
        UUID firstId = UUID.fromString("70000000-0000-0000-0000-000000000001");
        UUID secondId = UUID.fromString("70000000-0000-0000-0000-000000000002");
        MetadataStandard first = standard(firstId, "z_customer_id");
        MetadataStandard second = standard(secondId, "a_customer_name");
        MetadataStandardRepository repository = mock(MetadataStandardRepository.class);
        when(repository.findAllById(List.of(firstId))).thenReturn(List.of(first));

        var result = new MetadataStandardService(repository, mock(ModelingAssetReferenceService.class))
            .listForRelationshipGraph(Set.of(secondId, firstId), 1);

        assertThat(result).singleElement().satisfies(value -> assertThat(value.getId()).isEqualTo(firstId));
        verify(repository).findAllById(List.of(firstId));
    }

    @Test
    void tracksFullLifecycleAndImmutableVersionSnapshotsAcrossCreatePublishUpdateDeprecateArchiveRestore() {
        UUID id = UUID.fromString("70000000-0000-0000-0000-000000000099");
        MetadataStandardRepository repository = mock(MetadataStandardRepository.class);
        MetadataStandardVersionRepository versionRepo = mock(MetadataStandardVersionRepository.class);
        List<MetadataStandardVersion> savedVersions = new ArrayList<>();
        MetadataStandard[] stored = new MetadataStandard[1];

        when(repository.save(any(MetadataStandard.class))).thenAnswer(inv -> {
            MetadataStandard e = inv.getArgument(0);
            if (e.getId() == null) {
                e.setId(id);
            }
            stored[0] = e;
            return e;
        });
        when(repository.findById(id)).thenAnswer(inv -> Optional.ofNullable(stored[0]));
        when(versionRepo.save(any(MetadataStandardVersion.class))).thenAnswer(inv -> {
            MetadataStandardVersion v = inv.getArgument(0);
            if (v.getId() == null) {
                v.setId(UUID.randomUUID());
            }
            savedVersions.add(v);
            return v;
        });
        when(versionRepo.findByStandardIdOrderBySnapshotAtDescVersionDesc(id)).thenAnswer(inv -> {
            List<MetadataStandardVersion> copy = new ArrayList<>(savedVersions);
            Collections.reverse(copy);
            return copy;
        });

        MetadataStandardService service = new MetadataStandardService(
            repository,
            mock(ModelingAssetReferenceService.class),
            versionRepo
        );

        MetadataStandardUpsertRequest createReq = new MetadataStandardUpsertRequest();
        createReq.setFieldNameCn("手机号码");
        createReq.setFieldNameEn("mobile_no");
        createReq.setDataType("VARCHAR");
        createReq.setDataLength(11);
        createReq.setDomain("用户域");
        createReq.setDescription("11位手机号");

        var created = service.create(createReq);
        assertThat(created.getStatus()).isEqualTo(DataStandardStatus.DRAFT);
        assertThat(created.getVersion()).isEqualTo(1);

        var published = service.publish(id, "首版评审通过");
        assertThat(published.getStatus()).isEqualTo(DataStandardStatus.ACTIVE);
        assertThat(published.getPublishedAt()).isNotNull();

        createReq.setDataLength(20);
        var revised = service.update(id, createReq);
        assertThat(revised.getVersion()).isEqualTo(2);
        assertThat(revised.getDataLength()).isEqualTo(20);

        var deprecated = service.deprecate(id, "由国际手机号替代");
        assertThat(deprecated.getStatus()).isEqualTo(DataStandardStatus.DEPRECATED);
        assertThat(deprecated.getDeprecatedAt()).isNotNull();

        var archived = service.archive(id, "年度归档");
        assertThat(archived.getStatus()).isEqualTo(DataStandardStatus.ARCHIVED);
        assertThat(archived.getArchivedAt()).isNotNull();

        // Direct update of ARCHIVED standard is blocked
        assertThatThrownBy(() -> service.update(id, createReq))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.CONFLICT));

        var restored = service.restore(id, "重新启用修订");
        assertThat(restored.getStatus()).isEqualTo(DataStandardStatus.DRAFT);

        var history = service.versions(id);
        assertThat(history).hasSize(6);
        assertThat(history.stream().map(v -> v.getActionType()).toList())
            .containsExactly("RESTORE", "ARCHIVE", "DEPRECATE", "UPDATE", "PUBLISH", "CREATE");
        assertThat(history.get(5).getDataLength()).isEqualTo(11);
        assertThat(history.get(3).getDataLength()).isEqualTo(20);
    }

    private static MetadataStandard standard(UUID id, String name) {
        MetadataStandard value = new MetadataStandard();
        value.setId(id);
        value.setFieldNameEn(name);
        value.setFieldNameCn(name);
        value.setDataType("VARCHAR");
        value.setDomain("customer");
        value.setDescription(name);
        value.setVersion(1);
        return value;
    }
}
