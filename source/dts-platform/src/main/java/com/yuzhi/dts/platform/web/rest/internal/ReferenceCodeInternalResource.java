package com.yuzhi.dts.platform.web.rest.internal;

import com.yuzhi.dts.platform.domain.governance.StdCodeDirectory;
import com.yuzhi.dts.platform.domain.governance.StdCodeValue;
import com.yuzhi.dts.platform.repository.governance.StdCodeDirectoryRepository;
import com.yuzhi.dts.platform.repository.governance.StdCodeValueRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.services.DataApiQueryException;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal reference-code dictionary endpoints called exclusively by dts-dataservice (v2.2.5 S8/T03).
 */
@RestController
@RequestMapping("/api/internal/dict/v1")
@PreAuthorize(
    "hasAuthority('" + AuthoritiesConstants.SERVICE_INTERNAL + "') and authentication.name == 'service:dts-dataservice'"
)
@Transactional(readOnly = true)
public class ReferenceCodeInternalResource {

    static final String APP_CODE_HEADER = "X-DTS-App-Code";

    private final StdCodeDirectoryRepository directoryRepo;
    private final StdCodeValueRepository valueRepo;

    public ReferenceCodeInternalResource(
        StdCodeDirectoryRepository directoryRepo,
        StdCodeValueRepository valueRepo
    ) {
        this.directoryRepo = directoryRepo;
        this.valueRepo = valueRepo;
    }

    @GetMapping("/codes")
    public Map<String, Object> codes(
        @RequestHeader(APP_CODE_HEADER) String appCode,
        @RequestParam(required = false) String keyword
    ) {
        String kw = StringUtils.hasText(keyword) ? keyword.trim().toLowerCase(Locale.ROOT) : null;
        List<StdCodeDirectory> dirs = directoryRepo
            .findAll()
            .stream()
            .filter(ReferenceCodeInternalResource::isDirectoryEnabled)
            .filter(d -> {
                if (kw == null) return true;
                String c = d.getCodeTypeCode() != null ? d.getCodeTypeCode().toLowerCase(Locale.ROOT) : "";
                String n = d.getCodeTypeName() != null ? d.getCodeTypeName().toLowerCase(Locale.ROOT) : "";
                String b = d.getBizCatalog() != null ? d.getBizCatalog().toLowerCase(Locale.ROOT) : "";
                return c.contains(kw) || n.contains(kw) || b.contains(kw);
            })
            .sorted(Comparator.comparing(StdCodeDirectory::getCodeTypeCode, Comparator.nullsLast(String::compareToIgnoreCase)))
            .toList();

        List<Map<String, Object>> items = dirs
            .stream()
            .map(d -> {
                long count = valueRepo.countByCodeTypeId(d.getCodeTypeId());
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("code", d.getCodeTypeCode());
                m.put("codeTypeId", d.getCodeTypeId());
                m.put("name", d.getCodeTypeName());
                m.put("bizCatalog", d.getBizCatalog());
                m.put("stdLevel", d.getStdLevel());
                m.put("version", d.getVersion());
                m.put("status", d.getStatus());
                m.put("itemCount", count);
                return m;
            })
            .toList();

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("items", items);
        resp.put("total", items.size());
        return resp;
    }

    @GetMapping("/codes/{code}/items")
    public Map<String, Object> items(
        @PathVariable("code") String code,
        @RequestHeader(APP_CODE_HEADER) String appCode,
        @RequestParam(defaultValue = "false") boolean includeDisabled
    ) {
        String needle = code != null ? code.trim() : "";
        if (needle.isEmpty()) {
            throw DataApiQueryException.notFound();
        }
        StdCodeDirectory dir = directoryRepo
            .findAll()
            .stream()
            .filter(d ->
                d != null &&
                (needle.equalsIgnoreCase(d.getCodeTypeCode()) || needle.equalsIgnoreCase(d.getCodeTypeId()))
            )
            .findFirst()
            .orElseThrow(DataApiQueryException::notFound);

        if (!includeDisabled && !isDirectoryEnabled(dir)) {
            throw DataApiQueryException.notFound();
        }

        List<StdCodeValue> values = valueRepo.findByCodeTypeIdOrderBySortNumAscCodeValueAsc(dir.getCodeTypeId());

        List<Map<String, Object>> itemDtos = (values == null ? List.<StdCodeValue>of() : values)
            .stream()
            .filter(java.util.Objects::nonNull)
            .map(v -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("codeValue", v.getCodeValue());
                m.put("codeName", v.getCodeName());
                m.put("description", v.getDescription());
                m.put("sortNum", v.getSortNum());
                m.put("parentCode", v.getParentCode());
                m.put("isDefault", Boolean.TRUE.equals(v.getIsDefault()));
                return m;
            })
            .toList();

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", dir.getCodeTypeCode());
        resp.put("name", dir.getCodeTypeName());
        resp.put("status", dir.getStatus());
        resp.put("items", itemDtos);
        resp.put("total", itemDtos.size());
        return resp;
    }

    private static boolean isDirectoryEnabled(StdCodeDirectory dir) {
        return dir != null && (dir.getStatus() == null || dir.getStatus() == 1);
    }

    @ExceptionHandler(DataApiQueryException.class)
    ResponseEntity<Map<String, String>> rejected(DataApiQueryException ex) {
        return ResponseEntity.status(ex.status()).body(Map.of("code", ex.code(), "message", ex.getMessage()));
    }
}
