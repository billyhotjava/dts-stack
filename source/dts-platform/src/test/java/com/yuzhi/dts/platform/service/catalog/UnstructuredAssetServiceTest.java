package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.domain.catalog.CatalogUnstructuredAsset;
import com.yuzhi.dts.platform.repository.catalog.CatalogUnstructuredAssetRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.ClassificationUtils;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.security.OrganizationVisibilityService;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

class UnstructuredAssetServiceTest {

    @TempDir
    Path tempDir;

    private CatalogUnstructuredAssetRepository repository;
    private OrganizationVisibilityService orgVisibility;
    private AuditService auditService;
    private ClassificationUtils classificationUtils;
    private UnstructuredAssetService service;
    private List<CatalogUnstructuredAsset> store;

    @BeforeEach
    void setUp() {
        repository = mock(CatalogUnstructuredAssetRepository.class);
        orgVisibility = mock(OrganizationVisibilityService.class);
        auditService = mock(AuditService.class);
        classificationUtils = new ClassificationUtils(new MockEnvironment());
        store = new ArrayList<>();

        when(orgVisibility.isRoot("ROOT")).thenReturn(true);
        when(orgVisibility.resolveDefaultRootDept()).thenReturn(Optional.of("ROOT"));

        when(repository.save(any(CatalogUnstructuredAsset.class))).thenAnswer(inv -> {
            CatalogUnstructuredAsset asset = inv.getArgument(0);
            if (asset.getId() == null) {
                asset.setId(UUID.randomUUID());
            }
            store.removeIf(existing -> existing.getId().equals(asset.getId()));
            store.add(asset);
            return asset;
        });

        when(repository.findByIdAndStatus(any(UUID.class), anyString())).thenAnswer(inv -> {
            UUID id = inv.getArgument(0);
            String status = inv.getArgument(1);
            return store
                .stream()
                .filter(a -> id.equals(a.getId()) && status.equalsIgnoreCase(a.getStatus()))
                .findFirst();
        });

        when(
            repository.searchByStatus(anyString(), anyString(), anyString(), anyString(), anyString())
        ).thenAnswer(inv -> {
            String status = inv.getArgument(0);
            String category = inv.getArgument(1);
            String dataLevel = inv.getArgument(2);
            String keyword = inv.getArgument(3);
            return store
                .stream()
                .filter(a -> status.equalsIgnoreCase(a.getStatus()))
                .filter(a -> category.isEmpty() || category.equalsIgnoreCase(a.getCategory()))
                .filter(a -> dataLevel.isEmpty() || dataLevel.equalsIgnoreCase(a.getDataLevel()))
                .filter(a -> {
                    if (keyword.isEmpty()) return true;
                    String q = keyword.toLowerCase(Locale.ROOT);
                    return containsIgnoreCase(a.getName(), q) ||
                        containsIgnoreCase(a.getOriginalFilename(), q) ||
                        containsIgnoreCase(a.getTags(), q) ||
                        containsIgnoreCase(a.getDescription(), q) ||
                        containsIgnoreCase(a.getSha256(), q);
                })
                .toList();
        });

        service = new UnstructuredAssetService(
            repository,
            classificationUtils,
            orgVisibility,
            null,
            auditService,
            tempDir.toString(),
            1024L * 1024L // 1 MB test cap
        );
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("GAP-34 Part B: 上传合法业务文件计算 SHA-256 并安全落盘；拒绝 .sh / .exe / 超大文件与路径遍历")
    void uploadValidFormatComputesSha256AndRejectsDangerousFormats() throws Exception {
        authenticate("alice", AuthoritiesConstants.EMPLOYEE, "ROLE_INTERNAL");

        byte[] content = "航空发动机装配工艺规范 v2.2.5".getBytes(StandardCharsets.UTF_8);
        String expectedSha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        MockMultipartFile pdf = new MockMultipartFile("file", "../工艺规范.pdf", "application/pdf", content);

        Map<String, Object> uploaded = service.upload(
            pdf,
            new UnstructuredAssetService.UploadMetadata(
                "发动机装配工艺规范",
                "文档资料",
                "DATA_INTERNAL",
                null,
                "D02", // non-privileged user cannot spoof ownerDept; must bind to activeDept D01
                "工艺,规范",
                "标准工艺文档"
            ),
            "D01"
        );

        assertThat(uploaded.get("id")).isNotNull();
        assertThat(uploaded.get("name")).isEqualTo("发动机装配工艺规范");
        assertThat(uploaded.get("originalFilename")).isEqualTo("工艺规范.pdf");
        assertThat(uploaded.get("fileExt")).isEqualTo("pdf");
        assertThat(uploaded.get("fileSize")).isEqualTo((long) content.length);
        assertThat(uploaded.get("sha256")).isEqualTo(expectedSha256);
        assertThat(uploaded.get("category")).isEqualTo("DOCUMENT");
        assertThat(uploaded.get("dataLevel")).isEqualTo("DATA_INTERNAL");
        assertThat(uploaded.get("ownerDept")).isEqualTo("D01");
        assertThat(uploaded.get("uploadedBy")).isEqualTo("alice");

        CatalogUnstructuredAsset persisted = store.get(0);
        Path storedPath = tempDir.resolve(persisted.getStorageKey());
        assertThat(Files.exists(storedPath)).isTrue();
        assertThat(Files.readAllBytes(storedPath)).isEqualTo(content);
        assertThat(persisted.getStorageKey()).endsWith(".pdf").doesNotContain("..").doesNotContain("/");

        verify(auditService).auditAction(
            eq("CATALOG_UNSTRUCTURED_ASSET_UPLOAD"),
            eq(AuditStage.SUCCESS),
            eq(persisted.getId().toString()),
            any()
        );

        // Reject dangerous executable/script formats with HTTP 400
        MockMultipartFile shFile = new MockMultipartFile("file", "deploy.sh", "text/plain", "#!/bin/sh\necho hi".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> service.upload(shFile, null, "D01"))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST)
            );

        MockMultipartFile exeFile = new MockMultipartFile("file", "payload.exe", "application/octet-stream", new byte[] { 0x4D, 0x5A });
        assertThatThrownBy(() -> service.upload(exeFile, null, "D01"))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST)
            );

        MockMultipartFile jspFile = new MockMultipartFile("file", "shell.jsp", "text/plain", "<% out.print(1); %>".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> service.upload(jspFile, null, "D01"))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST)
            );

        // Reject oversized file (> 1MB test limit)
        MockMultipartFile huge = new MockMultipartFile("file", "drawing.dwg", "application/octet-stream", new byte[1024 * 1024 + 16]);
        assertThatThrownBy(() -> service.upload(huge, null, "D01"))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST)
            );

        // Reject path traversal storage key
        assertThatThrownBy(() -> service.resolveStoragePath("../etc/passwd"))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST)
            );

        // Only the 1 valid file was stored
        assertThat(store).hasSize(1);
    }

    @Test
    @DisplayName("GAP-34 Part B: 密级与部门隔离过滤生效，低密级用户不可见且禁止下载 DATA_SECRET，跨部门不可见")
    void clearanceAndDepartmentControlsFilterListAndBlockUnauthorizedDownload() throws Exception {
        // Seed assets as admin
        authenticate("admin", AuthoritiesConstants.ADMIN);

        UUID internalD10Id = uploadAsSeed("D10内部手册", "manual.docx", "DOCUMENT", "DATA_INTERNAL", "D10", "internal-bytes");
        UUID secretD10Id = uploadAsSeed("D10秘密图纸", "blueprint.dwg", "DRAWING", "DATA_SECRET", "D10", "secret-bytes");
        UUID internalD100Id = uploadAsSeed("D100部门文档", "other-dept.pdf", "DOCUMENT", "DATA_INTERNAL", "D100", "d100-bytes");
        UUID publicRootId = uploadAsSeed("全所公开规范", "public.ofd", "DOCUMENT", "DATA_PUBLIC", "ROOT", "root-bytes");

        // 1) Low-clearance user in D10 (ROLE_INTERNAL): sees D10 internal + ROOT public, NOT D10 secret, NOT D100 (no suffix collision!)
        authenticate("bob", AuthoritiesConstants.EMPLOYEE, "ROLE_INTERNAL");
        Map<String, Object> bobPage = service.list(null, null, null, 0, 20, "D10");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> bobItems = (List<Map<String, Object>>) bobPage.get("content");
        assertThat(bobPage.get("total")).isEqualTo(2);
        assertThat(bobItems)
            .extracting(m -> m.get("id"))
            .containsExactlyInAnyOrder(internalD10Id.toString(), publicRootId.toString());

        // Low-clearance user blocked from DATA_SECRET detail and download with 403 + FAIL audit
        assertThatThrownBy(() -> service.get(secretD10Id, "D10"))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN)
            );
        assertThatThrownBy(() -> service.prepareDownload(secretD10Id, "D10"))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN)
            );
        verify(auditService).auditAction(
            eq("CATALOG_UNSTRUCTURED_ASSET_DOWNLOAD"),
            eq(AuditStage.FAIL),
            eq(secretD10Id.toString()),
            any()
        );

        // User in D10 blocked from D100 asset (exact dept match, no suffix leak)
        assertThatThrownBy(() -> service.prepareDownload(internalD100Id, "D10"))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN)
            );

        // 2) Secret-clearance user in D10 CAN list and stream-download DATA_SECRET asset
        authenticate("secret_user", AuthoritiesConstants.EMPLOYEE, "ROLE_SECRET");
        Map<String, Object> secretPage = service.list(null, "DRAWING", "DATA_SECRET", 0, 20, "D10");
        assertThat(secretPage.get("total")).isEqualTo(1);

        UnstructuredAssetService.DownloadPayload download = service.prepareDownload(secretD10Id, "D10");
        assertThat(download.filename()).isEqualTo("blueprint.dwg");
        assertThat(download.resource().exists()).isTrue();
        try (InputStream in = download.resource().getInputStream()) {
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("secret-bytes");
        }
        verify(auditService).auditAction(
            eq("CATALOG_UNSTRUCTURED_ASSET_DOWNLOAD"),
            eq(AuditStage.SUCCESS),
            eq(secretD10Id.toString()),
            any()
        );
    }

    @Test
    @DisplayName("GAP-34 Part B: 非上传人普通用户与跨部门维护者删除/修改被拒绝 (403)，上传人或管理员可正常更新与删除")
    void nonOwnerDeleteRejectedAndOwnerCanUpdateAndDelete() throws Exception {
        authenticate("alice", AuthoritiesConstants.EMPLOYEE, "ROLE_INTERNAL");
        UUID assetId = uploadAsSeed("研发方案", "design.pdf", "DOCUMENT", "DATA_INTERNAL", "D01", "design-content");
        CatalogUnstructuredAsset persisted = store.get(0);
        Path physicalFile = tempDir.resolve(persisted.getStorageKey());
        assertThat(Files.exists(physicalFile)).isTrue();

        // Non-owner employee in same dept -> 403 on update and delete
        authenticate("bob", AuthoritiesConstants.EMPLOYEE, "ROLE_INTERNAL");
        assertThatThrownBy(() ->
            service.update(assetId, new UnstructuredAssetService.UpdateRequest("篡改名称", null, null, null, null), "D01")
        )
            .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN)
            );
        assertThatThrownBy(() -> service.delete(assetId, "D01"))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN)
            );
        assertThat(Files.exists(physicalFile)).isTrue();

        // Cross-department maintainer -> 403 on delete
        authenticate("other_dept_owner", AuthoritiesConstants.DEPT_DATA_OWNER, "ROLE_INTERNAL");
        assertThatThrownBy(() -> service.delete(assetId, "D02"))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN)
            );

        // Original uploader alice -> can update metadata and delete cleanly
        authenticate("alice", AuthoritiesConstants.EMPLOYEE, "ROLE_INTERNAL");
        Map<String, Object> updated = service.update(
            assetId,
            new UnstructuredAssetService.UpdateRequest("研发方案V2", "图纸设计", "DATA_INTERNAL", "v2,研发", "修订版"),
            "D01"
        );
        assertThat(updated.get("name")).isEqualTo("研发方案V2");
        assertThat(updated.get("category")).isEqualTo("DRAWING");
        assertThat(updated.get("tags")).isEqualTo("v2,研发");

        Map<String, Object> deleted = service.delete(assetId, "D01");
        assertThat(deleted.get("deleted")).isEqualTo(true);
        assertThat(Files.exists(physicalFile)).isFalse();
        assertThat(persisted.getStatus()).isEqualTo(CatalogUnstructuredAsset.STATUS_DELETED);

        // Subsequent get returns 404
        assertThatThrownBy(() -> service.get(assetId, "D01"))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND)
            );
    }

    @Test
    @DisplayName("GAP-34 Part B: 禁止上传或更新高于自身密级的资产、禁止非特权用户降级密级、调岗上传人不可跨部门改删")
    void enforcesWriteClearanceNoDowngradeAndDepartmentBoundCanManage() throws Exception {
        // 1) Upload above caller clearance -> AccessDeniedException (403) and zero disk/DB writes
        authenticate("alice", AuthoritiesConstants.EMPLOYEE, "ROLE_INTERNAL");
        MockMultipartFile secretFile = new MockMultipartFile(
            "file",
            "top-plan.pdf",
            "application/pdf",
            "classified".getBytes(StandardCharsets.UTF_8)
        );
        assertThatThrownBy(() ->
            service.upload(
                secretFile,
                new UnstructuredAssetService.UploadMetadata("机密方案", "DOCUMENT", "DATA_SECRET", null, "D01", null, null),
                "D01"
            )
        ).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThat(store).isEmpty();
        try (var files = Files.list(tempDir)) {
            assertThat(files.toList()).isEmpty();
        }

        // 2) Upload within clearance succeeds; updating above clearance -> AccessDeniedException (403)
        UUID internalId = uploadAsSeed("部门方案", "plan.pdf", "DOCUMENT", "DATA_INTERNAL", "D01", "internal-body");
        assertThatThrownBy(() ->
            service.update(
                internalId,
                new UnstructuredAssetService.UpdateRequest(null, null, "DATA_SECRET", null, null),
                "D01"
            )
        ).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);

        // 3) Non-privileged user with ROLE_SECRET cannot downgrade DATA_SECRET -> DATA_INTERNAL (403),
        //    but CAN upgrade DATA_INTERNAL -> DATA_SECRET within clearance
        authenticate("alice", AuthoritiesConstants.EMPLOYEE, "ROLE_SECRET");
        Map<String, Object> upgraded = service.update(
            internalId,
            new UnstructuredAssetService.UpdateRequest(null, null, "DATA_SECRET", null, null),
            "D01"
        );
        assertThat(upgraded.get("dataLevel")).isEqualTo("DATA_SECRET");

        assertThatThrownBy(() ->
            service.update(
                internalId,
                new UnstructuredAssetService.UpdateRequest(null, null, "DATA_INTERNAL", null, null),
                "D01"
            )
        ).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);

        assertThatThrownBy(() ->
            service.update(
                internalId,
                new UnstructuredAssetService.UpdateRequest(null, null, "DATA_PUBLIC", null, null),
                "D01"
            )
        ).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);

        // 4) Transferred uploader (alice moved from D01 -> D02) can NO LONGER manage (update/delete) D01 asset
        CatalogUnstructuredAsset persisted = store.get(0);
        assertThat(service.canManage(persisted, "D01")).isTrue();
        assertThat(service.canManage(persisted, "D02")).isFalse();
        assertThatThrownBy(() ->
            service.update(
                internalId,
                new UnstructuredAssetService.UpdateRequest("跨部门修改", null, null, null, null),
                "D02"
            )
        ).isInstanceOfSatisfying(ResponseStatusException.class, ex ->
            assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN)
        );
        assertThatThrownBy(() -> service.delete(internalId, "D02"))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN)
            );
    }

    @Test
    void rejectsDownloadWhenStoredBytesChangeWithoutChangingSize() throws Exception {
        authenticate("alice", AuthoritiesConstants.EMPLOYEE, "ROLE_INTERNAL");
        UUID assetId = uploadAsSeed("研发方案", "design.pdf", "DOCUMENT", "DATA_INTERNAL", "D01", "original");
        Files.writeString(tempDir.resolve(store.get(0).getStorageKey()), "modified");

        assertThatThrownBy(() -> service.prepareDownload(assetId, "D01"))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT)
            );
    }

    @Test
    @DisplayName("GAP-34 Part B: application.yml 配置持久化 unstructured-dir 默认目录而非 /tmp")
    void applicationYmlConfiguresPersistentUnstructuredStorageDir() throws Exception {
        Path appYml = Path.of("src/main/resources/config/application.yml");
        assertThat(Files.exists(appYml)).isTrue();
        String content = Files.readString(appYml, StandardCharsets.UTF_8);
        assertThat(content).contains(
            "unstructured-dir: ${DTS_STORAGE_UNSTRUCTURED_DIR:${DATA_STANDARD_STORAGE_DIR:/opt/dts/upload}/unstructured-assets}"
        );
    }

    private UUID uploadAsSeed(
        String name,
        String filename,
        String category,
        String dataLevel,
        String ownerDept,
        String body
    ) {
        MockMultipartFile file = new MockMultipartFile(
            "file",
            filename,
            "application/octet-stream",
            body.getBytes(StandardCharsets.UTF_8)
        );
        Map<String, Object> dto = service.upload(
            file,
            new UnstructuredAssetService.UploadMetadata(name, category, dataLevel, null, ownerDept, null, null),
            ownerDept
        );
        return UUID.fromString(String.valueOf(dto.get("id")));
    }

    private static void authenticate(String username, String... authorities) {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(username, "n/a", AuthorityUtils.createAuthorityList(authorities))
        );
    }

    private static boolean containsIgnoreCase(String value, String lowerNeedle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(lowerNeedle);
    }
}
