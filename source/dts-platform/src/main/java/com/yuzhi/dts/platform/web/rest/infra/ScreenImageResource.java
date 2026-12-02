package com.yuzhi.dts.platform.web.rest.infra;

import com.yuzhi.dts.platform.domain.infra.InfraScreenImageAsset;
import com.yuzhi.dts.platform.repository.infra.InfraScreenImageAssetRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.ApiResponses;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/infra/screen-images")
public class ScreenImageResource {

    private static final Logger LOG = LoggerFactory.getLogger(ScreenImageResource.class);
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("png", "jpg", "jpeg", "gif", "svg", "webp", "ico");
    private static final Set<String> STANDARD_CATEGORIES = Set.of("BACKGROUND", "ICON", "DECORATION", "GENERAL");
    private static final String[] MAINTAINER_ROLES = new String[] {
        AuthoritiesConstants.ADMIN,
        AuthoritiesConstants.OP_ADMIN,
        AuthoritiesConstants.INST_DATA_OWNER,
        AuthoritiesConstants.DEPT_DATA_OWNER,
        "ROLE_INST_DATA_DEV",
        "ROLE_DEPT_DATA_DEV",
        "ROLE_BI_ADMIN"
    };
    private static final long MAX_FILE_SIZE = 20L * 1024 * 1024; // 20 MB

    private final Path storageDir;
    private final InfraScreenImageAssetRepository assetRepository;

    @Autowired
    public ScreenImageResource(
        @Value("${dts.screen-images.storage-dir:/opt/dts/upload/screen-images}") String storageDirStr,
        InfraScreenImageAssetRepository assetRepository
    ) {
        this.storageDir = Path.of(storageDirStr).toAbsolutePath().normalize();
        this.assetRepository = assetRepository;
        try {
            Files.createDirectories(this.storageDir);
        } catch (IOException e) {
            LOG.warn("Failed to create screen-images dir {}: {}", storageDirStr, e.getMessage());
        }
    }

    public record UpdateScreenImageRequest(String displayName, String category) {}

    @GetMapping
    public ApiResponse<Map<String, Object>> list(
        @RequestParam(value = "category", required = false) String category,
        @RequestParam(value = "keyword", required = false) String keyword,
        @RequestParam(value = "page", defaultValue = "0") int page,
        @RequestParam(value = "size", defaultValue = "24") int size
    ) {
        reconcileLegacyDiskFiles();

        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(size, 200));
        String normCategory = normalizeFilterCategory(category);
        String normKeyword = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        String keywordPattern = normKeyword.isEmpty() ? "%" : "%" + normKeyword + "%";

        Page<InfraScreenImageAsset> result = assetRepository.search(
            normCategory,
            normKeyword,
            keywordPattern,
            PageRequest.of(safePage, safeSize)
        );
        List<Map<String, Object>> items = result.getContent().stream().map(this::toAssetDto).toList();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("page", result.getNumber());
        body.put("size", result.getSize());
        body.put("total", result.getTotalElements());
        body.put("totalPages", result.getTotalPages());
        return ApiResponses.ok(body);
    }

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<Map<String, String>> upload(
        @RequestPart("file") MultipartFile file,
        @RequestParam(value = "category", required = false) String category,
        @RequestParam(value = "displayName", required = false) String displayName
    ) {
        if (file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件不能为空");
        }
        if (file.getSize() > MAX_FILE_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件大小不能超过 20MB");
        }
        String originalName = file.getOriginalFilename();
        String ext = extractExtension(originalName);
        if (!ALLOWED_EXTENSIONS.contains(ext)) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "不支持的图片格式，仅允许: " + String.join(", ", ALLOWED_EXTENSIONS)
            );
        }

        String storedName = UUID.randomUUID() + "." + ext;
        Path target = storageDir.resolve(storedName).normalize();
        if (!target.startsWith(storageDir)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "非法文件名");
        }
        try {
            Files.createDirectories(storageDir);
            Files.copy(file.getInputStream(), target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            LOG.error("Failed to save screen image: {}", e.getMessage());
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "图片保存失败");
        }

        String normalizedCategory = normalizeAssetCategory(category);
        String resolvedDisplayName = resolveDisplayName(displayName, originalName, storedName);
        String contentType = resolveContentType(ext);
        Instant now = Instant.now();

        InfraScreenImageAsset asset = new InfraScreenImageAsset();
        asset.setId(UUID.randomUUID());
        asset.setFilename(storedName);
        asset.setOriginalName(truncate(originalName, 255));
        asset.setDisplayName(resolvedDisplayName);
        asset.setCategory(normalizedCategory);
        asset.setContentType(contentType);
        asset.setSizeBytes(file.getSize());
        asset.setUploadedBy(SecurityUtils.getCurrentUserLogin().orElse("anonymous"));
        asset.setCreatedAt(now);
        asset.setUpdatedAt(now);
        InfraScreenImageAsset saved = assetRepository.save(asset);

        String url = "/api/infra/screen-images/" + storedName;
        LOG.info("Screen image uploaded: {} → {} (category={})", originalName, url, normalizedCategory);
        Map<String, String> payload = new LinkedHashMap<>();
        payload.put("url", url);
        payload.put("filename", storedName);
        if (saved != null && saved.getId() != null) {
            payload.put("id", saved.getId().toString());
        }
        payload.put("displayName", resolvedDisplayName);
        payload.put("category", normalizedCategory);
        return ApiResponses.ok(payload);
    }

    @PutMapping("/{id}")
    public ApiResponse<Map<String, Object>> update(
        @PathVariable UUID id,
        @RequestBody(required = false) UpdateScreenImageRequest body
    ) {
        InfraScreenImageAsset asset = assetRepository
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "图片素材不存在"));
        assertCanManageAsset(asset);

        if (body != null) {
            String nextName = trimToNull(body.displayName());
            if (nextName != null) {
                asset.setDisplayName(truncate(nextName, 255));
            }
            String nextCategory = trimToNull(body.category());
            if (nextCategory != null) {
                asset.setCategory(normalizeAssetCategory(nextCategory));
            }
        }
        asset.setUpdatedAt(Instant.now());
        InfraScreenImageAsset saved = assetRepository.save(asset);
        return ApiResponses.ok(toAssetDto(saved == null ? asset : saved));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Map<String, Object>> delete(@PathVariable UUID id) {
        InfraScreenImageAsset asset = assetRepository
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "图片素材不存在"));
        assertCanManageAsset(asset);

        String filename = asset.getFilename();
        assetRepository.delete(asset);

        if (filename != null && !filename.isBlank() && !filename.contains("/") && !filename.contains("\\")) {
            Path filePath = storageDir.resolve(filename).normalize();
            if (filePath.startsWith(storageDir)) {
                try {
                    Files.deleteIfExists(filePath);
                } catch (IOException e) {
                    LOG.warn("Failed to remove image file {}: {}", filePath, e.getMessage());
                }
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deleted", true);
        result.put("id", id.toString());
        return ApiResponses.ok(result);
    }

    private void assertCanManageAsset(InfraScreenImageAsset asset) {
        if (SecurityUtils.hasCurrentUserAnyOfAuthorities(MAINTAINER_ROLES)) {
            return;
        }
        String currentUser = trimToNull(SecurityUtils.getCurrentUserLogin().orElse(null));
        String uploader = trimToNull(asset.getUploadedBy());
        boolean isOwner =
            currentUser != null &&
            uploader != null &&
            !"anonymous".equalsIgnoreCase(currentUser) &&
            !"anonymousUser".equalsIgnoreCase(currentUser) &&
            !"anonymous".equalsIgnoreCase(uploader) &&
            !"legacy".equalsIgnoreCase(uploader) &&
            uploader.equalsIgnoreCase(currentUser);
        if (!isOwner) {
            throw new AccessDeniedException("仅素材上传人或授权管理员可修改/删除大屏图片素材");
        }
    }

    @GetMapping("/{filename}")
    public ResponseEntity<Resource> serve(@PathVariable String filename) {
        String ext = extractExtension(filename);
        if (!ALLOWED_EXTENSIONS.contains(ext)) {
            return ResponseEntity.badRequest().build();
        }
        // Prevent path traversal
        Path filePath = storageDir.resolve(filename).normalize();
        if (!filePath.startsWith(storageDir)) {
            return ResponseEntity.badRequest().build();
        }
        try {
            Resource resource = new UrlResource(filePath.toUri());
            if (!resource.exists() || !resource.isReadable()) {
                return ResponseEntity.notFound().build();
            }
            String contentType = resolveContentType(ext);
            return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, contentType)
                .header(HttpHeaders.CACHE_CONTROL, "public, max-age=31536000, immutable")
                .body(resource);
        } catch (Exception e) {
            return ResponseEntity.notFound().build();
        }
    }

    private void reconcileLegacyDiskFiles() {
        if (!Files.isDirectory(storageDir)) {
            return;
        }
        Set<String> knownFilenames = assetRepository.findAllFilenames();
        if (knownFilenames == null) {
            knownFilenames = Set.of();
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(storageDir)) {
            for (Path entry : stream) {
                if (!Files.isRegularFile(entry)) {
                    continue;
                }
                String name = entry.getFileName().toString();
                String ext = extractExtension(name);
                if (!ALLOWED_EXTENSIONS.contains(ext) || knownFilenames.contains(name)) {
                    continue;
                }
                InfraScreenImageAsset legacy = new InfraScreenImageAsset();
                legacy.setId(UUID.randomUUID());
                legacy.setFilename(name);
                legacy.setOriginalName(truncate(name, 255));
                legacy.setDisplayName(resolveDisplayName(null, name, name));
                legacy.setCategory("GENERAL");
                legacy.setContentType(resolveContentType(ext));
                try {
                    legacy.setSizeBytes(Files.size(entry));
                    Instant mtime = Files.getLastModifiedTime(entry).toInstant();
                    legacy.setCreatedAt(mtime);
                    legacy.setUpdatedAt(mtime);
                } catch (IOException ignored) {
                    Instant now = Instant.now();
                    legacy.setCreatedAt(now);
                    legacy.setUpdatedAt(now);
                }
                legacy.setUploadedBy("legacy");
                try {
                    assetRepository.save(legacy);
                } catch (DataIntegrityViolationException ignored) {
                    // Concurrent request already indexed this file
                }
            }
        } catch (IOException e) {
            LOG.warn("Failed to reconcile legacy screen images in {}: {}", storageDir, e.getMessage());
        }
    }

    private Map<String, Object> toAssetDto(InfraScreenImageAsset asset) {
        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("id", asset.getId() == null ? null : asset.getId().toString());
        dto.put("filename", asset.getFilename());
        dto.put("url", "/api/infra/screen-images/" + asset.getFilename());
        dto.put("originalName", asset.getOriginalName());
        dto.put("displayName", asset.getDisplayName());
        dto.put("category", asset.getCategory());
        dto.put("contentType", asset.getContentType());
        dto.put("sizeBytes", asset.getSizeBytes());
        dto.put("uploadedBy", asset.getUploadedBy());
        dto.put("createdAt", asset.getCreatedAt());
        dto.put("updatedAt", asset.getUpdatedAt());
        return dto;
    }

    private static String normalizeAssetCategory(String raw) {
        String cleaned = trimToNull(raw);
        if (cleaned == null) {
            return "GENERAL";
        }
        String upper = cleaned.toUpperCase(Locale.ROOT);
        if (STANDARD_CATEGORIES.contains(upper)) {
            return upper;
        }
        String safe = upper.replaceAll("[^A-Z0-9_-]", "");
        if (safe.isEmpty()) {
            return "GENERAL";
        }
        return safe.length() > 64 ? safe.substring(0, 64) : safe;
    }

    private static String normalizeFilterCategory(String raw) {
        String cleaned = trimToNull(raw);
        if (cleaned == null || "ALL".equalsIgnoreCase(cleaned)) {
            return "";
        }
        return cleaned.toUpperCase(Locale.ROOT);
    }

    private static String resolveDisplayName(String displayName, String originalName, String storedName) {
        String explicit = trimToNull(displayName);
        if (explicit != null) {
            return truncate(explicit, 255);
        }
        String baseSource = trimToNull(originalName);
        if (baseSource == null) {
            baseSource = storedName;
        }
        int slash = Math.max(baseSource.lastIndexOf('/'), baseSource.lastIndexOf('\\'));
        if (slash >= 0 && slash + 1 < baseSource.length()) {
            baseSource = baseSource.substring(slash + 1);
        }
        int dot = baseSource.lastIndexOf('.');
        String base = dot > 0 ? baseSource.substring(0, dot) : baseSource;
        String cleaned = trimToNull(base);
        return truncate(cleaned == null ? storedName : cleaned, 255);
    }

    private static String resolveContentType(String ext) {
        return switch (ext) {
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "gif" -> "image/gif";
            case "svg" -> "image/svg+xml";
            case "webp" -> "image/webp";
            case "ico" -> "image/x-icon";
            default -> "application/octet-stream";
        };
    }

    private static String extractExtension(String filename) {
        if (filename == null) {
            return "";
        }
        int dot = filename.lastIndexOf('.');
        return dot >= 0 ? filename.substring(dot + 1).toLowerCase(Locale.ROOT).trim() : "";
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
}
