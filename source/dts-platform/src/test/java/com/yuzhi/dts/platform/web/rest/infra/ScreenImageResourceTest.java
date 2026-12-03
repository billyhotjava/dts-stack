package com.yuzhi.dts.platform.web.rest.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.domain.infra.InfraScreenImageAsset;
import com.yuzhi.dts.platform.repository.infra.InfraScreenImageAssetRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

class ScreenImageResourceTest {

    @TempDir
    Path tempDir;

    private Map<UUID, InfraScreenImageAsset> store;
    private InfraScreenImageAssetRepository repository;
    private ScreenImageResource resource;

    @BeforeEach
    void setUp() {
        store = new LinkedHashMap<>();
        repository = mock(InfraScreenImageAssetRepository.class);

        when(repository.save(any(InfraScreenImageAsset.class))).thenAnswer(inv -> {
            InfraScreenImageAsset asset = inv.getArgument(0);
            if (asset.getId() == null) {
                asset.setId(UUID.randomUUID());
            }
            store.put(asset.getId(), asset);
            return asset;
        });
        when(repository.findById(any(UUID.class))).thenAnswer(inv -> Optional.ofNullable(store.get(inv.getArgument(0))));
        when(repository.findAllFilenames()).thenAnswer(inv ->
            store.values().stream().map(InfraScreenImageAsset::getFilename).collect(Collectors.toSet())
        );
        doAnswer(inv -> {
            InfraScreenImageAsset asset = inv.getArgument(0);
            store.remove(asset.getId());
            return null;
        }).when(repository).delete(any(InfraScreenImageAsset.class));
        when(repository.search(anyString(), anyString(), anyString(), any(Pageable.class))).thenAnswer(inv -> {
            String category = inv.getArgument(0);
            String keyword = inv.getArgument(1);
            Pageable pageable = inv.getArgument(3);
            List<InfraScreenImageAsset> filtered = store
                .values()
                .stream()
                .filter(a -> category.isEmpty() || category.equalsIgnoreCase(a.getCategory()))
                .filter(a -> {
                    if (keyword.isEmpty()) {
                        return true;
                    }
                    String hay = ((a.getDisplayName() == null ? "" : a.getDisplayName()) +
                        " " +
                        (a.getOriginalName() == null ? "" : a.getOriginalName()) +
                        " " +
                        (a.getFilename() == null ? "" : a.getFilename())).toLowerCase(Locale.ROOT);
                    return hay.contains(keyword);
                })
                .sorted(Comparator.comparing(InfraScreenImageAsset::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
            int start = (int) Math.min(pageable.getOffset(), filtered.size());
            int end = Math.min(start + pageable.getPageSize(), filtered.size());
            return new PageImpl<>(filtered.subList(start, end), pageable, filtered.size());
        });

        resource = new ScreenImageResource(tempDir.toString(), repository);
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @SuppressWarnings("unchecked")
    void uploadRecordsMetadataFiltersUpdatesAndDeletesFile() throws Exception {
        authenticate("alice", AuthoritiesConstants.EMPLOYEE);
        byte[] fakePng = new byte[] { (byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a };
        MockMultipartFile bgFile = new MockMultipartFile("file", "cockpit-bg.png", "image/png", fakePng);
        MockMultipartFile iconFile = new MockMultipartFile("file", "alarm-icon.svg", "image/svg+xml", "<svg/>".getBytes(StandardCharsets.UTF_8));

        ApiResponse<Map<String, String>> bgRes = resource.upload(bgFile, "background", "指挥大屏主背景");
        assertThat(bgRes.getData()).containsKeys("url", "filename", "id", "displayName", "category");
        assertThat(bgRes.getData().get("category")).isEqualTo("BACKGROUND");
        assertThat(bgRes.getData().get("displayName")).isEqualTo("指挥大屏主背景");
        String bgFilename = bgRes.getData().get("filename");
        UUID bgId = UUID.fromString(bgRes.getData().get("id"));
        assertThat(Files.exists(tempDir.resolve(bgFilename))).isTrue();

        ApiResponse<Map<String, String>> iconRes = resource.upload(iconFile, "ICON", null);
        assertThat(iconRes.getData().get("category")).isEqualTo("ICON");
        assertThat(iconRes.getData().get("displayName")).isEqualTo("alarm-icon");

        // Filter by category
        ApiResponse<Map<String, Object>> bgList = resource.list("BACKGROUND", null, 0, 24);
        List<Map<String, Object>> bgItems = (List<Map<String, Object>>) bgList.getData().get("items");
        assertThat(bgItems).hasSize(1);
        assertThat(bgItems.get(0).get("displayName")).isEqualTo("指挥大屏主背景");
        assertThat(bgItems.get(0).get("url")).isEqualTo("/api/infra/screen-images/" + bgFilename);
        assertThat(bgItems.get(0).get("canManage")).isEqualTo(true);

        // Filter by keyword
        ApiResponse<Map<String, Object>> kwList = resource.list(null, "alarm", 0, 24);
        List<Map<String, Object>> kwItems = (List<Map<String, Object>>) kwList.getData().get("items");
        assertThat(kwItems).hasSize(1);
        assertThat(kwItems.get(0).get("category")).isEqualTo("ICON");

        // Update displayName and category
        ApiResponse<Map<String, Object>> updated = resource.update(
            bgId,
            new ScreenImageResource.UpdateScreenImageRequest("夜间科技背景", "DECORATION")
        );
        assertThat(updated.getData().get("displayName")).isEqualTo("夜间科技背景");
        assertThat(updated.getData().get("category")).isEqualTo("DECORATION");
        assertThat(updated.getData().get("canManage")).isEqualTo(true);
        assertThat(store.get(bgId).getDisplayName()).isEqualTo("夜间科技背景");
        assertThat(store.get(bgId).getCategory()).isEqualTo("DECORATION");

        // Serve still works cleanly
        ResponseEntity<Resource> served = resource.serve(bgFilename);
        assertThat(served.getStatusCode().value()).isEqualTo(200);
        assertThat(served.getHeaders().getFirst("Content-Type")).isEqualTo("image/png");

        // Delete removes metadata and physical file
        ApiResponse<Map<String, Object>> deleted = resource.delete(bgId);
        assertThat(deleted.getData().get("deleted")).isEqualTo(true);
        assertThat(store).doesNotContainKey(bgId);
        assertThat(Files.exists(tempDir.resolve(bgFilename))).isFalse();

        // Deleting missing ID returns 404
        assertThatThrownBy(() -> resource.delete(bgId))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("404");
    }

    @Test
    @SuppressWarnings("unchecked")
    void listReconcilesLegacyDiskFilesAutomatically() throws Exception {
        Files.write(tempDir.resolve("legacy-banner.png"), new byte[] { 1, 2, 3, 4 });

        ApiResponse<Map<String, Object>> listRes = resource.list(null, null, 0, 24);
        List<Map<String, Object>> items = (List<Map<String, Object>>) listRes.getData().get("items");

        assertThat(items).hasSize(1);
        assertThat(items.get(0).get("filename")).isEqualTo("legacy-banner.png");
        assertThat(items.get(0).get("category")).isEqualTo("GENERAL");
        assertThat(items.get(0).get("uploadedBy")).isEqualTo("legacy");
        assertThat(items.get(0).get("canManage")).isEqualTo(false);
        assertThat(Set.copyOf(repository.findAllFilenames())).contains("legacy-banner.png");

        UUID legacyId = UUID.fromString(String.valueOf(items.get(0).get("id")));
        authenticate("legacy", AuthoritiesConstants.EMPLOYEE);
        List<Map<String, Object>> legacyUserItems = (List<Map<String, Object>>) resource.list(null, null, 0, 24).getData().get("items");
        assertThat(legacyUserItems.get(0).get("canManage")).isEqualTo(false);
        assertThatThrownBy(() ->
            resource.update(legacyId, new ScreenImageResource.UpdateScreenImageRequest("越权改名", "ICON"))
        ).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> resource.delete(legacyId)).isInstanceOf(AccessDeniedException.class);

        authenticate("instleader", AuthoritiesConstants.INST_LEADER);
        List<Map<String, Object>> leaderItems = (List<Map<String, Object>>) resource.list(null, null, 0, 24).getData().get("items");
        assertThat(leaderItems.get(0).get("canManage")).isEqualTo(true);
        ApiResponse<Map<String, Object>> updated = resource.update(
            legacyId,
            new ScreenImageResource.UpdateScreenImageRequest("历史横幅", "BACKGROUND")
        );
        assertThat(updated.getData().get("displayName")).isEqualTo("历史横幅");
        assertThat(updated.getData().get("canManage")).isEqualTo(true);
        assertThat(resource.delete(legacyId).getData().get("deleted")).isEqualTo(true);
    }

    @Test
    @SuppressWarnings("unchecked")
    void restrictsUpdateAndDeleteToUploaderOrMaintainerRoles() throws Exception {
        authenticate("alice", AuthoritiesConstants.EMPLOYEE);
        byte[] fakePng = new byte[] { (byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a };
        MockMultipartFile bgFile = new MockMultipartFile("file", "team-bg.png", "image/png", fakePng);
        ApiResponse<Map<String, String>> uploaded = resource.upload(bgFile, "BACKGROUND", "团队背景");
        UUID assetId = UUID.fromString(uploaded.getData().get("id"));
        String filename = uploaded.getData().get("filename");

        // Uploader sees canManage=true on own asset
        List<Map<String, Object>> aliceItems = (List<Map<String, Object>>) resource.list(null, null, 0, 24).getData().get("items");
        assertThat(aliceItems.get(0).get("canManage")).isEqualTo(true);

        // Unauthenticated caller -> canManage=false & 403 AccessDeniedException
        SecurityContextHolder.clearContext();
        List<Map<String, Object>> anonItems = (List<Map<String, Object>>) resource.list(null, null, 0, 24).getData().get("items");
        assertThat(anonItems.get(0).get("canManage")).isEqualTo(false);
        assertThatThrownBy(() ->
            resource.update(assetId, new ScreenImageResource.UpdateScreenImageRequest("匿名篡改", "ICON"))
        ).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> resource.delete(assetId)).isInstanceOf(AccessDeniedException.class);

        // Non-uploader non-privileged user -> canManage=false & 403 AccessDeniedException
        authenticate("bob", AuthoritiesConstants.EMPLOYEE);
        List<Map<String, Object>> bobItems = (List<Map<String, Object>>) resource.list(null, null, 0, 24).getData().get("items");
        assertThat(bobItems.get(0).get("canManage")).isEqualTo(false);
        assertThatThrownBy(() ->
            resource.update(assetId, new ScreenImageResource.UpdateScreenImageRequest("越权修改", "ICON"))
        ).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> resource.delete(assetId)).isInstanceOf(AccessDeniedException.class);
        assertThat(store).containsKey(assetId);
        assertThat(Files.exists(tempDir.resolve(filename))).isTrue();

        // Deprecated legacy role names are no longer granted maintainer privilege
        for (String deprecatedRole : List.of("ROLE_INST_DATA_DEV", "ROLE_DEPT_DATA_DEV", "ROLE_BI_ADMIN")) {
            authenticate("legacy-role-user", deprecatedRole);
            List<Map<String, Object>> deprecatedItems = (List<Map<String, Object>>) resource
                .list(null, null, 0, 24)
                .getData()
                .get("items");
            assertThat(deprecatedItems.get(0).get("canManage")).isEqualTo(false);
            assertThatThrownBy(() ->
                resource.update(assetId, new ScreenImageResource.UpdateScreenImageRequest("过期角色更新", "ICON"))
            ).isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> resource.delete(assetId)).isInstanceOf(AccessDeniedException.class);
        }

        // Live platform maintainer roles can view canManage=true and update/delete another user's asset
        for (String role : List.of(
            AuthoritiesConstants.ADMIN,
            AuthoritiesConstants.OP_ADMIN,
            AuthoritiesConstants.INST_DATA_OWNER,
            AuthoritiesConstants.DEPT_DATA_OWNER,
            AuthoritiesConstants.INST_LEADER,
            AuthoritiesConstants.DEPT_LEADER
        )) {
            authenticate("maintainer", role);
            List<Map<String, Object>> maintainerItems = (List<Map<String, Object>>) resource
                .list(null, null, 0, 24)
                .getData()
                .get("items");
            assertThat(maintainerItems.get(0).get("canManage")).isEqualTo(true);
            ApiResponse<Map<String, Object>> res = resource.update(
                assetId,
                new ScreenImageResource.UpdateScreenImageRequest("维护者更新-" + role, "BACKGROUND")
            );
            assertThat(res.getData().get("displayName")).isEqualTo("维护者更新-" + role);
            assertThat(res.getData().get("canManage")).isEqualTo(true);
        }

        authenticate("deptleader", AuthoritiesConstants.DEPT_LEADER);
        ApiResponse<Map<String, Object>> deleted = resource.delete(assetId);
        assertThat(deleted.getData().get("deleted")).isEqualTo(true);
        assertThat(store).doesNotContainKey(assetId);
        assertThat(Files.exists(tempDir.resolve(filename))).isFalse();
    }

    private void authenticate(String username, String... roles) {
        var authorities = Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(username, "n/a", authorities));
    }
}
