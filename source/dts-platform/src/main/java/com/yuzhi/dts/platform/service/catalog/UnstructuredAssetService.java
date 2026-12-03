package com.yuzhi.dts.platform.service.catalog;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.domain.catalog.CatalogUnstructuredAsset;
import com.yuzhi.dts.platform.repository.catalog.CatalogUnstructuredAssetRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.ClassificationUtils;
import com.yuzhi.dts.platform.security.CurrentUserDeptResolver;
import com.yuzhi.dts.platform.security.DepartmentUtils;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.security.policy.DataLevel;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.security.OrganizationVisibilityService;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.lang.Nullable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/**
 * Unstructured business file asset repository service (protocol 2.3.2.3-3 / PG-031).
 * Manages safe disk storage, SHA-256 integrity, classification clearance, department visibility, and audit trails.
 */
@Service
@Transactional
public class UnstructuredAssetService {

    private static final Logger LOG = LoggerFactory.getLogger(UnstructuredAssetService.class);

    public static final long DEFAULT_MAX_FILE_SIZE_BYTES = 50L * 1024 * 1024; // 50 MB

    public static final Set<String> ALLOWED_EXTENSIONS = Set.of(
        "pdf",
        "doc",
        "docx",
        "xls",
        "xlsx",
        "ppt",
        "pptx",
        "txt",
        "md",
        "csv",
        "json",
        "xml",
        "png",
        "jpg",
        "jpeg",
        "gif",
        "webp",
        "svg",
        "bmp",
        "tif",
        "tiff",
        "mp4",
        "mp3",
        "wav",
        "zip",
        "dwg",
        "dxf",
        "ofd"
    );

    private static final Set<String> DANGEROUS_EXTENSIONS = Set.of(
        "exe",
        "sh",
        "bat",
        "cmd",
        "ps1",
        "jsp",
        "jspx",
        "jar",
        "war",
        "ear",
        "class",
        "dll",
        "so",
        "msi",
        "com",
        "vbs",
        "scr",
        "php",
        "asp",
        "aspx"
    );

    private static final Map<String, String> CATEGORY_ALIASES = Map.ofEntries(
        Map.entry("DOCUMENT", "DOCUMENT"),
        Map.entry("文档资料", "DOCUMENT"),
        Map.entry("DRAWING", "DRAWING"),
        Map.entry("图纸设计", "DRAWING"),
        Map.entry("MEDIA", "MEDIA"),
        Map.entry("音视频", "MEDIA"),
        Map.entry("ARCHIVE", "ARCHIVE"),
        Map.entry("归档压缩", "ARCHIVE"),
        Map.entry("OTHER", "OTHER"),
        Map.entry("其他", "OTHER")
    );

    private static final int STREAM_BUFFER_SIZE = 8192;

    private final CatalogUnstructuredAssetRepository assetRepository;
    private final ClassificationUtils classificationUtils;
    private final OrganizationVisibilityService organizationVisibilityService;
    private final CurrentUserDeptResolver currentUserDeptResolver;
    private final AuditService auditService;
    private final Path storageDir;
    private final long maxFileSizeBytes;

    @Autowired
    public UnstructuredAssetService(
        CatalogUnstructuredAssetRepository assetRepository,
        @Nullable ClassificationUtils classificationUtils,
        @Nullable OrganizationVisibilityService organizationVisibilityService,
        @Nullable CurrentUserDeptResolver currentUserDeptResolver,
        @Nullable AuditService auditService,
        @Value("${dts.storage.unstructured-dir:/opt/dts/upload/unstructured-assets}") String storageDirStr,
        @Value("${dts.storage.unstructured-max-bytes:52428800}") long maxFileSizeBytes
    ) {
        this.assetRepository = assetRepository;
        this.classificationUtils = classificationUtils;
        this.organizationVisibilityService = organizationVisibilityService;
        this.currentUserDeptResolver = currentUserDeptResolver;
        this.auditService = auditService;
        this.storageDir = Path.of(storageDirStr).toAbsolutePath().normalize();
        this.maxFileSizeBytes = maxFileSizeBytes > 0 ? maxFileSizeBytes : DEFAULT_MAX_FILE_SIZE_BYTES;
        try {
            Files.createDirectories(this.storageDir);
        } catch (IOException ex) {
            LOG.warn("Failed to initialize unstructured asset storage dir {}: {}", this.storageDir, ex.getMessage());
        }
    }

    public record UploadMetadata(
        String name,
        String category,
        String dataLevel,
        UUID domainId,
        String ownerDept,
        String tags,
        String description
    ) {}

    public record UpdateRequest(
        String name,
        String category,
        String dataLevel,
        String tags,
        String description
    ) {}

    public record DownloadPayload(
        Resource resource,
        String filename,
        String contentType,
        long fileSize,
        String sha256
    ) {}

    @Transactional(readOnly = true)
    public Map<String, Object> list(
        String keyword,
        String category,
        String dataLevel,
        int page,
        int size,
        String activeDeptHeader
    ) {
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(size, 200));
        String normCategory = normalizeFilterCategory(category);
        String normDataLevel = normalizeFilterDataLevel(dataLevel);
        String normKeyword = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        String keywordPattern = normKeyword.isEmpty() ? "%" : "%" + normKeyword + "%";

        String effectiveDept = resolveEffectiveDept(activeDeptHeader);
        List<CatalogUnstructuredAsset> candidates = assetRepository.searchByStatus(
            CatalogUnstructuredAsset.STATUS_ACTIVE,
            normCategory,
            normDataLevel,
            normKeyword,
            keywordPattern
        );
        List<CatalogUnstructuredAsset> visible = candidates
            .stream()
            .filter(asset -> canRead(asset, effectiveDept))
            .toList();

        int total = visible.size();
        int totalPages = total == 0 ? 0 : (total + safeSize - 1) / safeSize;
        int fromIndex = Math.min(safePage * safeSize, total);
        int toIndex = Math.min(fromIndex + safeSize, total);
        List<Map<String, Object>> pageItems = visible
            .subList(fromIndex, toIndex)
            .stream()
            .map(asset -> toDto(asset, effectiveDept))
            .toList();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("content", pageItems);
        body.put("page", safePage);
        body.put("size", safeSize);
        body.put("total", total);
        body.put("totalPages", totalPages);
        return body;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> get(UUID id, String activeDeptHeader) {
        CatalogUnstructuredAsset asset = requireActiveAsset(id);
        String effectiveDept = resolveEffectiveDept(activeDeptHeader);
        assertCanRead(asset, effectiveDept, false);
        return toDto(asset, effectiveDept);
    }

    public Map<String, Object> upload(MultipartFile file, UploadMetadata metadata, String activeDeptHeader) {
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "上传文件不能为空");
        }
        if (file.getSize() > maxFileSizeBytes) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, maxSizeExceededMessage());
        }

        String originalFilename = sanitizeOriginalFilename(file.getOriginalFilename());
        String ext = extractExtension(originalFilename);
        validateExtension(ext);

        String resolvedDataLevel = normalizeWriteDataLevel(metadata != null ? metadata.dataLevel() : null);
        assertWriteDataLevelAllowed(resolvedDataLevel, null);
        String resolvedCategory = normalizeAssetCategory(metadata != null ? metadata.category() : null);
        String resolvedName = resolveDisplayName(metadata != null ? metadata.name() : null, originalFilename);
        String effectiveDept = resolveEffectiveDept(activeDeptHeader);
        String resolvedOwnerDept = resolveUploadOwnerDept(metadata != null ? metadata.ownerDept() : null, effectiveDept);
        String uploader = SecurityUtils.getCurrentUserLogin().orElse("anonymous");

        String storageKey = UUID.randomUUID() + "." + ext;
        Path targetPath = resolveStoragePath(storageKey);

        WrittenFile written = writeAndDigest(file, targetPath);

        Instant now = Instant.now();
        CatalogUnstructuredAsset entity = new CatalogUnstructuredAsset();
        entity.setId(UUID.randomUUID());
        entity.setName(resolvedName);
        entity.setOriginalFilename(truncate(originalFilename, 255));
        entity.setFileExt(ext);
        entity.setContentType(resolveContentType(ext));
        entity.setFileSize(written.bytesWritten());
        entity.setSha256(written.sha256());
        entity.setStorageKey(storageKey);
        entity.setCategory(resolvedCategory);
        entity.setDomainId(metadata != null ? metadata.domainId() : null);
        entity.setOwnerDept(truncate(resolvedOwnerDept, 128));
        entity.setDataLevel(resolvedDataLevel);
        entity.setTags(truncate(trimToNull(metadata != null ? metadata.tags() : null), 512));
        entity.setDescription(trimToNull(metadata != null ? metadata.description() : null));
        entity.setStatus(CatalogUnstructuredAsset.STATUS_ACTIVE);
        entity.setUploadedBy(truncate(uploader, 128));
        entity.setCreatedDate(now);
        entity.setLastModifiedDate(now);

        CatalogUnstructuredAsset saved;
        try {
            saved = assetRepository.save(entity);
        } catch (RuntimeException ex) {
            deleteFileQuietly(targetPath);
            throw ex;
        }
        CatalogUnstructuredAsset effective = saved != null ? saved : entity;

        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("summary", "上传非结构化文件资产：" + effective.getName());
        auditPayload.put("targetName", effective.getName());
        auditPayload.put("originalFilename", effective.getOriginalFilename());
        auditPayload.put("fileExt", effective.getFileExt());
        auditPayload.put("fileSize", effective.getFileSize());
        auditPayload.put("sha256", effective.getSha256());
        auditPayload.put("category", effective.getCategory());
        auditPayload.put("dataLevel", effective.getDataLevel());
        auditPayload.put("ownerDept", effective.getOwnerDept());
        audit("CATALOG_UNSTRUCTURED_ASSET_UPLOAD", AuditStage.SUCCESS, effective.getId().toString(), auditPayload);

        return toDto(effective, effectiveDept);
    }

    @Transactional(readOnly = true)
    public DownloadPayload prepareDownload(UUID id, String activeDeptHeader) {
        CatalogUnstructuredAsset asset = requireActiveAsset(id);
        String effectiveDept = resolveEffectiveDept(activeDeptHeader);
        assertCanRead(asset, effectiveDept, true);

        Path filePath = resolveStoragePath(asset.getStorageKey());
        if (!Files.exists(filePath) || !Files.isRegularFile(filePath)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "物理文件不存在或已被清理");
        }

        long fileSize = verifyStoredFile(asset, filePath);

        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("summary", "下载非结构化文件资产：" + asset.getName());
        auditPayload.put("targetName", asset.getName());
        auditPayload.put("originalFilename", asset.getOriginalFilename());
        auditPayload.put("fileSize", fileSize);
        auditPayload.put("sha256", asset.getSha256());
        auditPayload.put("dataLevel", asset.getDataLevel());
        auditPayload.put("ownerDept", asset.getOwnerDept());
        audit("CATALOG_UNSTRUCTURED_ASSET_DOWNLOAD", AuditStage.SUCCESS, asset.getId().toString(), auditPayload);

        String downloadFilename = sanitizeDownloadFilename(asset.getOriginalFilename(), asset.getName(), asset.getFileExt());
        String contentType = StringUtils.hasText(asset.getContentType())
            ? asset.getContentType()
            : resolveContentType(asset.getFileExt());
        return new DownloadPayload(
            new FileSystemResource(filePath),
            downloadFilename,
            contentType,
            fileSize,
            asset.getSha256()
        );
    }

    private long verifyStoredFile(CatalogUnstructuredAsset asset, Path filePath) {
        try (InputStream input = Files.newInputStream(filePath)) {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[STREAM_BUFFER_SIZE];
            long fileSize = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                fileSize += read;
                if (fileSize > asset.getFileSize()) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "文件大小与资产登记不符");
                }
                sha256.update(buffer, 0, read);
            }
            if (fileSize != asset.getFileSize() || !HexFormat.of().formatHex(sha256.digest()).equals(asset.getSha256())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "文件完整性校验未通过");
            }
            return fileSize;
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "文件读取失败", ex);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    public Map<String, Object> update(UUID id, UpdateRequest request, String activeDeptHeader) {
        CatalogUnstructuredAsset asset = requireActiveAsset(id);
        String effectiveDept = resolveEffectiveDept(activeDeptHeader);
        assertCanManage(asset, effectiveDept);

        if (request != null) {
            String nextName = trimToNull(request.name());
            if (nextName != null) {
                asset.setName(truncate(nextName, 255));
            }
            if (request.category() != null) {
                asset.setCategory(normalizeAssetCategory(request.category()));
            }
            if (request.dataLevel() != null && !request.dataLevel().isBlank()) {
                String nextDataLevel = normalizeWriteDataLevel(request.dataLevel());
                assertWriteDataLevelAllowed(nextDataLevel, asset.getDataLevel());
                asset.setDataLevel(nextDataLevel);
            }
            if (request.tags() != null) {
                asset.setTags(truncate(trimToNull(request.tags()), 512));
            }
            if (request.description() != null) {
                asset.setDescription(trimToNull(request.description()));
            }
        }
        asset.setLastModifiedDate(Instant.now());
        CatalogUnstructuredAsset saved = assetRepository.save(asset);
        CatalogUnstructuredAsset effective = saved != null ? saved : asset;

        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("summary", "更新非结构化文件资产元数据：" + effective.getName());
        auditPayload.put("targetName", effective.getName());
        auditPayload.put("category", effective.getCategory());
        auditPayload.put("dataLevel", effective.getDataLevel());
        auditPayload.put("tags", effective.getTags());
        audit("CATALOG_UNSTRUCTURED_ASSET_UPDATE", AuditStage.SUCCESS, effective.getId().toString(), auditPayload);

        return toDto(effective, effectiveDept);
    }

    public Map<String, Object> delete(UUID id, String activeDeptHeader) {
        CatalogUnstructuredAsset asset = requireActiveAsset(id);
        String effectiveDept = resolveEffectiveDept(activeDeptHeader);
        assertCanManage(asset, effectiveDept);

        String storageKey = asset.getStorageKey();
        asset.setStatus(CatalogUnstructuredAsset.STATUS_DELETED);
        asset.setLastModifiedDate(Instant.now());
        assetRepository.save(asset);

        if (StringUtils.hasText(storageKey)) {
            try {
                Path filePath = resolveStoragePath(storageKey);
                deleteFileQuietly(filePath);
            } catch (ResponseStatusException ex) {
                LOG.warn("Skipped removing invalid storage key {} for asset {}: {}", storageKey, id, ex.getReason());
            }
        }

        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("summary", "删除非结构化文件资产：" + asset.getName());
        auditPayload.put("targetName", asset.getName());
        auditPayload.put("originalFilename", asset.getOriginalFilename());
        auditPayload.put("sha256", asset.getSha256());
        audit("CATALOG_UNSTRUCTURED_ASSET_DELETE", AuditStage.SUCCESS, asset.getId().toString(), auditPayload);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deleted", true);
        result.put("id", id.toString());
        return result;
    }

    Path resolveStoragePath(String storageKey) {
        String key = trimToNull(storageKey);
        if (key == null || key.contains("..") || key.contains("/") || key.contains("\\") || key.indexOf('\0') >= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "非法存储路径标识");
        }
        Path resolved = storageDir.resolve(key).normalize();
        if (!resolved.startsWith(storageDir) || resolved.equals(storageDir)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "非法存储路径标识");
        }
        return resolved;
    }

    boolean canRead(CatalogUnstructuredAsset asset, String effectiveDept) {
        if (asset == null || !CatalogUnstructuredAsset.STATUS_ACTIVE.equalsIgnoreCase(asset.getStatus())) {
            return false;
        }
        if (isSuperAdmin()) {
            return true;
        }
        return levelAllowed(asset) && departmentAllowed(asset, effectiveDept);
    }

    boolean canManage(CatalogUnstructuredAsset asset, String effectiveDept) {
        if (asset == null || !CatalogUnstructuredAsset.STATUS_ACTIVE.equalsIgnoreCase(asset.getStatus())) {
            return false;
        }
        if (isSuperAdmin()) {
            return true;
        }
        if (SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.INSTITUTE_PRIVILEGED_ROLES)) {
            return levelAllowed(asset);
        }
        if (isUploader(asset)) {
            return levelAllowed(asset) && departmentAllowed(asset, effectiveDept);
        }
        if (SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.CATALOG_MAINTAINERS)) {
            return levelAllowed(asset) && departmentAllowed(asset, effectiveDept);
        }
        return false;
    }

    private void assertCanRead(CatalogUnstructuredAsset asset, String effectiveDept, boolean auditDownloadFailure) {
        if (isSuperAdmin()) {
            return;
        }
        if (!levelAllowed(asset)) {
            if (auditDownloadFailure) {
                auditDownloadDenied(asset, "CLEARANCE_DENIED", "密级权限不足，拒绝下载");
            }
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前账号密级权限不足，无法访问该文件资产");
        }
        if (!departmentAllowed(asset, effectiveDept)) {
            if (auditDownloadFailure) {
                auditDownloadDenied(asset, "DEPARTMENT_DENIED", "部门可见范围不匹配，拒绝下载");
            }
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前部门上下文无权访问该文件资产");
        }
    }

    private void assertCanManage(CatalogUnstructuredAsset asset, String effectiveDept) {
        if (!canManage(asset, effectiveDept)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅文件上传人或授权目录维护人员可修改/删除该文件资产");
        }
    }

    private void assertWriteDataLevelAllowed(String targetLevelName, @Nullable String existingLevelName) {
        if (isSuperAdmin()) {
            return;
        }
        DataLevel targetLevel = DataLevel.normalize(targetLevelName);
        DataLevel callerMaxLevel = resolveUserMaxDataLevel();
        if (targetLevel == null || callerMaxLevel == null || targetLevel.rank() > callerMaxLevel.rank()) {
            throw new AccessDeniedException("当前账号密级权限不足，不能上传或设置高于自身密级的文件资产: " + targetLevelName);
        }
        if (
            existingLevelName != null &&
            !SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.INSTITUTE_PRIVILEGED_ROLES)
        ) {
            DataLevel existingLevel = DataLevel.normalize(existingLevelName);
            if (existingLevel != null && targetLevel.rank() < existingLevel.rank()) {
                throw new AccessDeniedException(
                    "非特权用户禁止降低非结构化文件资产密级（当前密级：" + existingLevel.name() + "，目标密级：" + targetLevel.name() + "）"
                );
            }
        }
    }

    private boolean levelAllowed(CatalogUnstructuredAsset asset) {
        if (isSuperAdmin()) {
            return true;
        }
        DataLevel resourceLevel = DataLevel.normalize(asset.getDataLevel());
        if (resourceLevel == null) {
            return false;
        }
        DataLevel userMaxLevel = resolveUserMaxDataLevel();
        return userMaxLevel != null && userMaxLevel.rank() >= resourceLevel.rank();
    }

    private DataLevel resolveUserMaxDataLevel() {
        if (classificationUtils != null) {
            Optional<String> explicit = classificationUtils.getCurrentUserExplicitMaxLevel();
            if (explicit.isPresent()) {
                DataLevel parsed = DataLevel.normalize(explicit.orElseThrow());
                if (parsed != null) {
                    return parsed;
                }
            }
            DataLevel fallback = DataLevel.normalize(classificationUtils.getCurrentUserMaxLevel());
            if (fallback != null) {
                return fallback;
            }
        }
        if (SecurityUtils.hasCurrentUserAnyOfAuthorities("ROLE_CONFIDENTIAL", "ROLE_TOP_SECRET")) {
            return DataLevel.DATA_CONFIDENTIAL;
        }
        if (SecurityUtils.hasCurrentUserAnyOfAuthorities("ROLE_SECRET")) {
            return DataLevel.DATA_SECRET;
        }
        if (SecurityUtils.hasCurrentUserAnyOfAuthorities("ROLE_INTERNAL")) {
            return DataLevel.DATA_INTERNAL;
        }
        if (SecurityUtils.hasCurrentUserAnyOfAuthorities("ROLE_PUBLIC")) {
            return DataLevel.DATA_PUBLIC;
        }
        return DataLevel.DATA_INTERNAL;
    }

    private boolean departmentAllowed(CatalogUnstructuredAsset asset, String effectiveDept) {
        if (
            isSuperAdmin() ||
            SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.INSTITUTE_PRIVILEGED_ROLES)
        ) {
            return true;
        }
        String ownerDept = trimToNull(asset.getOwnerDept());
        if (ownerDept == null) {
            return true;
        }
        if (organizationVisibilityService != null && organizationVisibilityService.isRoot(ownerDept)) {
            return true;
        }
        String normalizedOwner = DepartmentUtils.normalize(ownerDept);
        if (normalizedOwner.isEmpty()) {
            return true;
        }
        String normalizedContext = DepartmentUtils.normalize(effectiveDept);
        return !normalizedContext.isEmpty() && normalizedOwner.equals(normalizedContext);
    }

    private String resolveEffectiveDept(String activeDeptHeader) {
        if (currentUserDeptResolver != null) {
            return currentUserDeptResolver.resolveEffectiveActiveDept(activeDeptHeader);
        }
        boolean privileged =
            isSuperAdmin() ||
            SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.INSTITUTE_PRIVILEGED_ROLES);
        String userDept = SecurityUtils.getCurrentUserDept().map(String::trim).filter(s -> !s.isEmpty()).orElse(null);
        if (!privileged) {
            return userDept != null ? userDept : trimToNull(activeDeptHeader);
        }
        String requested = trimToNull(activeDeptHeader);
        return requested != null ? requested : userDept;
    }

    private String resolveUploadOwnerDept(String requestedOwnerDept, String effectiveDept) {
        boolean institutePrivileged =
            isSuperAdmin() ||
            SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.INSTITUTE_PRIVILEGED_ROLES);
        if (institutePrivileged) {
            String explicit = trimToNull(requestedOwnerDept);
            if (explicit != null) {
                return explicit;
            }
            if (StringUtils.hasText(effectiveDept)) {
                return effectiveDept.trim();
            }
            if (organizationVisibilityService != null) {
                return organizationVisibilityService.resolveDefaultRootDept().orElse(null);
            }
            return null;
        }
        return trimToNull(effectiveDept);
    }

    private boolean isSuperAdmin() {
        return (
            SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.OP_ADMIN, AuthoritiesConstants.ADMIN) ||
            SecurityUtils.isOpAdminAccount()
        );
    }

    private boolean isUploader(CatalogUnstructuredAsset asset) {
        String currentUser = trimToNull(SecurityUtils.getCurrentUserLogin().orElse(null));
        String uploader = trimToNull(asset.getUploadedBy());
        return (
            currentUser != null &&
            uploader != null &&
            !"anonymous".equalsIgnoreCase(currentUser) &&
            !"anonymousUser".equalsIgnoreCase(currentUser) &&
            !"anonymous".equalsIgnoreCase(uploader) &&
            uploader.equalsIgnoreCase(currentUser)
        );
    }

    private CatalogUnstructuredAsset requireActiveAsset(UUID id) {
        if (id == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "资产ID不能为空");
        }
        return assetRepository
            .findByIdAndStatus(id, CatalogUnstructuredAsset.STATUS_ACTIVE)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "非结构化文件资产不存在"));
    }

    private WrittenFile writeAndDigest(MultipartFile file, Path targetPath) {
        try {
            Files.createDirectories(storageDir);
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            long totalBytes = 0L;
            byte[] buffer = new byte[STREAM_BUFFER_SIZE];
            try (InputStream in = file.getInputStream(); OutputStream out = Files.newOutputStream(targetPath)) {
                int read;
                while ((read = in.read(buffer)) != -1) {
                    totalBytes += read;
                    if (totalBytes > maxFileSizeBytes) {
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, maxSizeExceededMessage());
                    }
                    sha256.update(buffer, 0, read);
                    out.write(buffer, 0, read);
                }
            } catch (ResponseStatusException ex) {
                deleteFileQuietly(targetPath);
                throw ex;
            } catch (IOException ex) {
                deleteFileQuietly(targetPath);
                LOG.error("Failed to store unstructured asset at {}: {}", targetPath, ex.getMessage());
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "文件保存失败");
            }
            if (totalBytes <= 0L) {
                deleteFileQuietly(targetPath);
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "上传文件不能为空");
            }
            String hexDigest = HexFormat.of().formatHex(sha256.digest());
            return new WrittenFile(totalBytes, hexDigest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        } catch (IOException ex) {
            LOG.error("Failed to prepare unstructured asset storage directory {}: {}", storageDir, ex.getMessage());
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "文件存储目录不可用");
        }
    }

    private void validateExtension(String ext) {
        if (!StringUtils.hasText(ext)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件缺少扩展名，不允许上传");
        }
        if (DANGEROUS_EXTENSIONS.contains(ext)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "出于安全策略，禁止上传可执行或脚本文件: ." + ext);
        }
        if (!ALLOWED_EXTENSIONS.contains(ext)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的文件格式: ." + ext);
        }
    }

    private String maxSizeExceededMessage() {
        long maxMb = Math.max(1L, maxFileSizeBytes / (1024L * 1024L));
        return "文件大小不能超过 " + maxMb + "MB";
    }

    private Map<String, Object> toDto(CatalogUnstructuredAsset asset, String effectiveDept) {
        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("id", asset.getId() != null ? asset.getId().toString() : null);
        dto.put("name", asset.getName());
        dto.put("originalFilename", asset.getOriginalFilename());
        dto.put("fileExt", asset.getFileExt());
        dto.put("contentType", asset.getContentType());
        dto.put("fileSize", asset.getFileSize());
        dto.put("sha256", asset.getSha256());
        dto.put("category", asset.getCategory());
        dto.put("domainId", asset.getDomainId() != null ? asset.getDomainId().toString() : null);
        dto.put("ownerDept", asset.getOwnerDept());
        dto.put("dataLevel", asset.getDataLevel());
        dto.put("tags", asset.getTags());
        dto.put("description", asset.getDescription());
        dto.put("status", asset.getStatus());
        dto.put("uploadedBy", asset.getUploadedBy());
        dto.put("createdDate", asset.getCreatedDate());
        dto.put("lastModifiedDate", asset.getLastModifiedDate());
        dto.put("canManage", canManage(asset, effectiveDept));
        return dto;
    }

    private void auditDownloadDenied(CatalogUnstructuredAsset asset, String reasonCode, String reason) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("summary", "拒绝下载非结构化文件资产：" + asset.getName());
        payload.put("targetName", asset.getName());
        payload.put("reasonCode", reasonCode);
        payload.put("reason", reason);
        payload.put("dataLevel", asset.getDataLevel());
        payload.put("ownerDept", asset.getOwnerDept());
        audit("CATALOG_UNSTRUCTURED_ASSET_DOWNLOAD", AuditStage.FAIL, asset.getId().toString(), payload);
    }

    private void audit(String actionCode, AuditStage stage, String resourceId, Map<String, Object> payload) {
        if (auditService != null) {
            auditService.auditAction(actionCode, stage, resourceId, payload);
        }
    }

    private void deleteFileQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ex) {
            LOG.warn("Failed to delete unstructured asset file {}: {}", path, ex.getMessage());
        }
    }

    private static String normalizeWriteDataLevel(String raw) {
        String trimmed = trimToNull(raw);
        if (trimmed == null) {
            return DataLevel.DATA_INTERNAL.name();
        }
        DataLevel parsed = DataLevel.normalize(trimmed);
        if (parsed == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "无效的数据密级: " + trimmed);
        }
        return parsed.name();
    }

    private static String normalizeFilterDataLevel(String raw) {
        String trimmed = trimToNull(raw);
        if (trimmed == null || "ALL".equalsIgnoreCase(trimmed)) {
            return "";
        }
        DataLevel parsed = DataLevel.normalize(trimmed);
        return parsed != null ? parsed.name() : trimmed.toUpperCase(Locale.ROOT);
    }

    private static String normalizeAssetCategory(String raw) {
        String trimmed = trimToNull(raw);
        if (trimmed == null) {
            return "OTHER";
        }
        String alias = CATEGORY_ALIASES.get(trimmed);
        if (alias != null) {
            return alias;
        }
        String upper = trimmed.toUpperCase(Locale.ROOT);
        alias = CATEGORY_ALIASES.get(upper);
        if (alias != null) {
            return alias;
        }
        String safe = upper.replaceAll("[^A-Z0-9_-]", "");
        if (safe.isEmpty()) {
            return "OTHER";
        }
        return truncate(safe, 64);
    }

    private static String normalizeFilterCategory(String raw) {
        String trimmed = trimToNull(raw);
        if (trimmed == null || "ALL".equalsIgnoreCase(trimmed)) {
            return "";
        }
        String alias = CATEGORY_ALIASES.get(trimmed);
        if (alias != null) {
            return alias;
        }
        String upper = trimmed.toUpperCase(Locale.ROOT);
        alias = CATEGORY_ALIASES.get(upper);
        return alias != null ? alias : upper;
    }

    private static String sanitizeOriginalFilename(String rawFilename) {
        String value = trimToNull(rawFilename);
        if (value == null) {
            return "";
        }
        String cleaned = value.replace('\0', '_').replace('\r', '_').replace('\n', '_');
        int slash = Math.max(cleaned.lastIndexOf('/'), cleaned.lastIndexOf('\\'));
        if (slash >= 0) {
            cleaned = cleaned.substring(slash + 1);
        }
        return cleaned.trim();
    }

    private static String sanitizeDownloadFilename(String originalFilename, String displayName, String ext) {
        String base = sanitizeOriginalFilename(originalFilename);
        if (!StringUtils.hasText(base)) {
            String name = sanitizeOriginalFilename(displayName);
            base = StringUtils.hasText(name) ? name : "asset";
            if (StringUtils.hasText(ext) && !base.toLowerCase(Locale.ROOT).endsWith("." + ext.toLowerCase(Locale.ROOT))) {
                base = base + "." + ext.toLowerCase(Locale.ROOT);
            }
        }
        return base.replace("\"", "_");
    }

    private static String resolveDisplayName(String explicitName, String originalFilename) {
        String explicit = trimToNull(explicitName);
        if (explicit != null) {
            return truncate(explicit, 255);
        }
        int dot = originalFilename.lastIndexOf('.');
        String base = dot > 0 ? originalFilename.substring(0, dot) : originalFilename;
        String cleaned = trimToNull(base);
        return truncate(cleaned != null ? cleaned : originalFilename, 255);
    }

    private static String extractExtension(String filename) {
        if (!StringUtils.hasText(filename)) {
            return "";
        }
        int dot = filename.lastIndexOf('.');
        if (dot <= 0 || dot == filename.length() - 1) {
            return "";
        }
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT).trim();
    }

    private static String resolveContentType(String ext) {
        if (ext == null) {
            return "application/octet-stream";
        }
        return switch (ext.toLowerCase(Locale.ROOT)) {
            case "pdf" -> "application/pdf";
            case "doc" -> "application/msword";
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "xls" -> "application/vnd.ms-excel";
            case "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "ppt" -> "application/vnd.ms-powerpoint";
            case "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation";
            case "txt" -> "text/plain; charset=utf-8";
            case "md" -> "text/markdown; charset=utf-8";
            case "csv" -> "text/csv; charset=utf-8";
            case "json" -> "application/json";
            case "xml" -> "application/xml";
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "gif" -> "image/gif";
            case "webp" -> "image/webp";
            case "svg" -> "image/svg+xml";
            case "bmp" -> "image/bmp";
            case "tif", "tiff" -> "image/tiff";
            case "mp4" -> "video/mp4";
            case "mp3" -> "audio/mpeg";
            case "wav" -> "audio/wav";
            case "zip" -> "application/zip";
            case "ofd" -> "application/ofd";
            default -> "application/octet-stream";
        };
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() > maxLength ? value.substring(0, maxLength) : value;
    }

    private record WrittenFile(long bytesWritten, String sha256) {}
}
