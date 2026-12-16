package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentity;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.ingestion.IngestionServiceClient;
import com.yuzhi.dts.platform.service.ingestion.ResModelResolver;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.Layer;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;

class ResModelResolverTest {
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    @Test
    void requiresActiveDtsIngestionGrantAndTheExactBoundSourceModel() {
        UUID plan = UUID.randomUUID(), id = UUID.randomUUID(), source = UUID.randomUUID();
        String table = "public.ods_wind_res_series";
        var request = new ResModelService.Request(plan, null, null, "最新名称", source, table, false);
        var command = ResModelService.command(request, plan, UUID.randomUUID()).withLayerSelection(Layer.ODS, "ODS_RAW");
        var model = new ModelSpecSnapshotCodec(new ObjectMapper()).toCreatedView(id, command, Instant.now());
        var directory = mock(AdminDirectoryGateway.class);
        var user = new AdminDirectoryGateway.ModelingUser("tester", "user", "测试", "wind", "风电",
            List.of("ROLE_INST_DATA_OWNER"), true, "GENERAL");
        when(directory.currentModelingUser("tester")).thenReturn(user);
        var principal = new DefaultOAuth2AuthenticatedPrincipal("user", Map.of("directory_user_id", "tester"), List.of());
        var auth = new UsernamePasswordAuthenticationToken(principal, null, List.of());
        SecurityContextHolder.getContext().setAuthentication(auth);
        var targets = mock(ModelIngestionTargetService.class);
        var client = mock(IngestionServiceClient.class);
        var resolver = new ResModelResolver(targets, new ModelingIdentityService(directory), "default", client);
        var project = UUID.randomUUID().toString();
        var bindings = List.of(Map.of("projectId", project, "table", table, "planId", plan.toString(),
            "planName", "设计", "modelId", id.toString(), "name", "原名"),
            Map.of("projectId", "legacy", "table", "public.legacy"));
        when(client.resCases(Map.of("targetDataSourceId", source.toString())))
            .thenReturn(new ApiResponse<>(200, "ok", Map.of("projects", bindings)));
        when(targets.candidatesForUser("default", "tester")).thenAnswer(call -> {
            assertThat(ModelingIdentity.current().id()).isEqualTo("tester");
            return List.of(model);
        });
        assertThat(resolver.importModels(source, bindings)).singleElement().satisfies(row ->
            assertThat(row).containsEntry("name", "最新名称").containsEntry("projectId", project));
        assertThat(resolver.importModels(UUID.randomUUID(), bindings)).isEmpty();
        resolver.requireCurrent(source, table);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isSameAs(auth);
        assertThat(ModelingIdentity.optional()).isEmpty();
        org.mockito.Mockito.doReturn(List.of()).when(targets).candidatesForUser("default", "tester");
        assertThatThrownBy(() -> resolver.requireCurrent(source, table)).hasMessageContaining("409");
    }
}
