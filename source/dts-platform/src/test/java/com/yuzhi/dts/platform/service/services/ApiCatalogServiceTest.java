package com.yuzhi.dts.platform.service.services;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.service.SvcApi;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.service.SvcApiMetricHourlyRepository;
import com.yuzhi.dts.platform.repository.service.SvcApiRepository;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetIdentity;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetType;
import com.yuzhi.dts.platform.service.catalog.CodeAssetGrantWriter;
import com.yuzhi.dts.platform.service.services.dto.ApiServiceUpsertRequest;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ApiCatalogServiceTest {

    @Mock
    private SvcApiRepository apiRepository;

    @Mock
    private SvcApiMetricHourlyRepository metricRepository;

    @Mock
    private CatalogDatasetRepository datasetRepository;

    @Mock
    private CodeAssetGrantWriter codeAssetGrantWriter;

    @Test
    void createSyncsApiServiceAsCodeAsset() {
        ApiCatalogService service = new ApiCatalogService(apiRepository, metricRepository, datasetRepository, new ObjectMapper(), codeAssetGrantWriter);
        when(apiRepository.findFirstByCodeIgnoreCase("contract_summary_api")).thenReturn(Optional.empty());
        when(apiRepository.save(any(SvcApi.class))).thenAnswer(invocation -> {
            SvcApi api = invocation.getArgument(0);
            api.setId(UUID.fromString("11111111-2222-3333-4444-555555555555"));
            return api;
        });
        when(metricRepository.sumCallsSince(any(), any())).thenReturn(0L);
        when(metricRepository.sumMaskedSince(any(), any())).thenReturn(0L);
        when(metricRepository.sumDeniesSince(any(), any())).thenReturn(0L);

        service.create(
            new ApiServiceUpsertRequest(
                "contract_summary_api",
                "Contract Summary API",
                null,
                "POST",
                "/openapi/contract-summary",
                "INTERNAL",
                10,
                1000,
                null,
                List.of(),
                List.of(),
                null,
                null
            ),
            "sysadmin"
        );

        ArgumentCaptor<CatalogAssetIdentity> identityCaptor = ArgumentCaptor.forClass(CatalogAssetIdentity.class);
        verify(codeAssetGrantWriter).upsertCodeAsset(identityCaptor.capture(), any(), any(), any(), any());
        CatalogAssetIdentity identity = identityCaptor.getValue();
        org.assertj.core.api.Assertions.assertThat(identity.type()).isEqualTo(CatalogAssetType.API_SERVICE);
        org.assertj.core.api.Assertions.assertThat(identity.assetId()).isEqualTo("11111111-2222-3333-4444-555555555555");

        // Sprint110 F6 D4/T03: the external address is fixed by the code; API-level QPS/daily limits are no longer kept.
        ArgumentCaptor<SvcApi> saved = ArgumentCaptor.forClass(SvcApi.class);
        verify(apiRepository).save(saved.capture());
        org.assertj.core.api.Assertions.assertThat(saved.getValue().getPath()).isEqualTo("/openapi/data/v1/contract_summary_api");
        org.assertj.core.api.Assertions.assertThat(saved.getValue().getMethod()).isEqualTo("POST");
        org.assertj.core.api.Assertions.assertThat(saved.getValue().getQpsLimit()).isNull();
        org.assertj.core.api.Assertions.assertThat(saved.getValue().getDailyLimit()).isNull();
    }

    @Test
    void publishRequiresDatasetAndResponseFields() {
        ApiCatalogService service = new ApiCatalogService(apiRepository, metricRepository, datasetRepository, new ObjectMapper(), codeAssetGrantWriter);
        SvcApi api = new SvcApi();
        UUID id = UUID.fromString("11111111-2222-3333-4444-555555555556");
        api.setId(id);
        api.setCode("contract_summary_api");
        when(apiRepository.findById(id)).thenReturn(Optional.of(api));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.publish(id, null, "sysadmin"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("绑定数据集");
        verify(apiRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void createRejectsMalformedOrTakenCodes() {
        ApiCatalogService service = new ApiCatalogService(apiRepository, metricRepository, datasetRepository, new ObjectMapper(), codeAssetGrantWriter);
        for (String bad : List.of("合同接口", "a", "contract/subjects", "_contract", "contract subjects")) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.create(request(bad), "sysadmin"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("格式不正确");
        }
        SvcApi existing = new SvcApi();
        existing.setCode("contract.subjects");
        existing.setName("合同课题主表对外查询服务");
        when(apiRepository.findFirstByCodeIgnoreCase("Contract.Subjects")).thenReturn(Optional.of(existing));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.create(request("Contract.Subjects"), "sysadmin"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("合同课题主表对外查询服务");
        verify(apiRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void updateKeepsTheCodeFixed() {
        ApiCatalogService service = new ApiCatalogService(apiRepository, metricRepository, datasetRepository, new ObjectMapper(), codeAssetGrantWriter);
        SvcApi api = new SvcApi();
        UUID id = UUID.fromString("11111111-2222-3333-4444-555555555557");
        api.setId(id);
        api.setCode("contract.subjects");
        api.setName("old");
        when(apiRepository.findById(id)).thenReturn(Optional.of(api));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.update(id, request("contract.subject_v2"), "sysadmin"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("创建后不能修改");
        verify(apiRepository, org.mockito.Mockito.never()).save(any());

        when(apiRepository.save(any(SvcApi.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(metricRepository.sumCallsSince(any(), any())).thenReturn(0L);
        when(metricRepository.sumMaskedSince(any(), any())).thenReturn(0L);
        when(metricRepository.sumDeniesSince(any(), any())).thenReturn(0L);
        service.update(id, request("contract.subjects"), "sysadmin");
        org.assertj.core.api.Assertions.assertThat(api.getCode()).isEqualTo("contract.subjects");
        org.assertj.core.api.Assertions.assertThat(api.getName()).isEqualTo("Contract Summary API");
        org.assertj.core.api.Assertions.assertThat(api.getPath()).isEqualTo("/openapi/data/v1/contract.subjects");
    }

    private static ApiServiceUpsertRequest request(String code) {
        return new ApiServiceUpsertRequest(code, "Contract Summary API", null, "POST", null, "INTERNAL", null, null, null, List.of(), List.of(), null, null);
    }
}
