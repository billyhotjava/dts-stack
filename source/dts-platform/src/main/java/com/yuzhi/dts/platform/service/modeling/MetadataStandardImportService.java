package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.modeling.DataStandardStatus;
import com.yuzhi.dts.platform.domain.modeling.MetadataStandard;
import com.yuzhi.dts.platform.domain.modeling.StandardPackageImportRun;
import com.yuzhi.dts.platform.domain.modeling.StandardPackageImportRunItem;
import com.yuzhi.dts.platform.repository.modeling.MetadataStandardRepository;
import com.yuzhi.dts.platform.repository.modeling.StandardPackageImportRunItemRepository;
import com.yuzhi.dts.platform.repository.modeling.StandardPackageImportRunRepository;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.modeling.dto.MetadataStandardImportResultDto;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

@Service
@Transactional
public class MetadataStandardImportService {

    /** 旧单文件直导路径的 run 来源标识，与标准包 UPLOAD/BUILTIN 区分。 */
    public static final String SOURCE_LEGACY_SINGLE = "LEGACY_SINGLE";

    private final MetadataStandardRepository repository;
    private final MetadataStandardService service;
    private final StandardPackageImportRunRepository runRepository;
    private final StandardPackageImportRunItemRepository runItemRepository;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate rowTransactionTemplate;

    public MetadataStandardImportService(
        MetadataStandardRepository repository,
        MetadataStandardService service,
        StandardPackageImportRunRepository runRepository,
        StandardPackageImportRunItemRepository runItemRepository,
        ObjectMapper objectMapper
    ) {
        this(repository, service, runRepository, runItemRepository, objectMapper, null);
    }

    @Autowired
    public MetadataStandardImportService(
        MetadataStandardRepository repository,
        MetadataStandardService service,
        StandardPackageImportRunRepository runRepository,
        StandardPackageImportRunItemRepository runItemRepository,
        ObjectMapper objectMapper,
        @Autowired(required = false) PlatformTransactionManager transactionManager
    ) {
        this.repository = repository;
        this.service = service;
        this.runRepository = runRepository;
        this.runItemRepository = runItemRepository;
        this.objectMapper = objectMapper;
        if (transactionManager != null) {
            TransactionTemplate template = new TransactionTemplate(transactionManager);
            template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            this.rowTransactionTemplate = template;
        } else {
            this.rowTransactionTemplate = null;
        }
    }

    /**
     * Backward-compatible entry point delegating to {@link #importFile(MultipartFile)}.
     */
    public MetadataStandardImportResultDto importCsv(MultipartFile file) {
        return importFile(file);
    }

    /**
     * Imports metadata standards (data elements) from native Excel ({@code .xlsx}/{@code .xls})
     * or UTF-8 {@code .csv} with English headers or Chinese header aliases.
     */
    public MetadataStandardImportResultDto importFile(MultipartFile file) {
        MetadataStandardImportResultDto result = new MetadataStandardImportResultDto();
        if (file == null || file.isEmpty()) {
            result.addError("未上传文件或文件为空");
            return result;
        }
        List<StandardPackageImportRunItem> runItems = new ArrayList<>();

        try {
            byte[] bytes = file.getBytes();
            List<List<String>> rows = StandardTabularReader.readFirstSheet(file.getOriginalFilename(), bytes);
            if (rows.isEmpty() || StandardTabularReader.isBlankRow(rows.get(0))) {
                result.addError("导入文件表头为空");
                return result;
            }
            Map<String, Integer> index = StandardTabularReader.buildHeaderIndex(
                rows.get(0),
                StandardTabularReader.METADATA_STANDARD_HEADER_ALIASES
            );
            if (!index.containsKey("field_name_cn") || !index.containsKey("field_name_en")) {
                result.addError("导入文件必须包含表头：field_name_cn,field_name_en（或中文表头：字段中文名,字段英文名）");
                return result;
            }

            for (int i = 1; i < rows.size(); i++) {
                int rowNumber = i + 1;
                List<String> values = rows.get(i);
                if (StandardTabularReader.isBlankRow(values)) {
                    continue;
                }
                result.setTotalRows(result.getTotalRows() + 1);
                MetadataStandardCsvSupport.ElementRow row = MetadataStandardCsvSupport.buildElementRow(key ->
                    readCell(values, index, key)
                );
                if (row.hasError()) {
                    result.addError("第 " + rowNumber + " 行：" + row.error());
                    result.setSkipped(result.getSkipped() + 1);
                    continue;
                }

                MetadataStandardUpsertRequest req = row.request();
                try {
                    RowOutcome outcome = importRowInIsolatedTransaction(req);
                    if (outcome == null) {
                        continue;
                    }
                    if (outcome.isSkipped()) {
                        result.addError("第 " + rowNumber + " 行：" + outcome.errorMessage());
                        result.setSkipped(result.getSkipped() + 1);
                        continue;
                    }
                    runItems.add(
                        runItem(
                            runItems.size() + 1,
                            outcome.entityId(),
                            outcome.action(),
                            outcome.beforeImage()
                        )
                    );
                    if ("UPDATE".equals(outcome.action())) {
                        result.setUpdated(result.getUpdated() + 1);
                    } else {
                        result.setCreated(result.getCreated() + 1);
                    }
                } catch (RuntimeException ex) {
                    result.addError("第 " + rowNumber + " 行：" + req.getFieldNameEn() + " 导入失败：" + safeMessage(ex));
                    result.setSkipped(result.getSkipped() + 1);
                }
            }
        } catch (Exception ex) {
            result.addError("读取导入文件失败：" + safeMessage(ex));
        }
        if (!runItems.isEmpty()) {
            StandardPackageImportRun run = new StandardPackageImportRun();
            run.setPackageName(StringUtils.hasText(file.getOriginalFilename()) ? file.getOriginalFilename() : "metadata-standards.csv");
            run.setSource(SOURCE_LEGACY_SINGLE);
            run.setStatus(StandardPackageApplyService.STATUS_APPLIED);
            run.setSummary("数据元单文件导入：新增 " + result.getCreated() + "，更新 " + result.getUpdated());
            run.setCreatedBy(SecurityUtils.getCurrentUserLogin().orElse("system"));
            StandardPackageImportRun saved = runRepository.save(run);
            for (StandardPackageImportRunItem item : runItems) {
                item.setRunId(saved.getId());
            }
            runItemRepository.saveAll(runItems);
        }
        return result;
    }

    private String readCell(List<String> values, Map<String, Integer> index, String key) {
        String value = StandardTabularReader.getCell(values, index, key);
        if (value == null) {
            return null;
        }
        if ("nullable".equals(key) || "is_pk".equals(key)) {
            if ("是".equals(value) || "1".equals(value)) {
                return "Y";
            }
            if ("否".equals(value) || "0".equals(value)) {
                return "N";
            }
        }
        return value;
    }

    private StandardPackageImportRunItem runItem(int seq, String entityId, String action, Map<String, Object> beforeImage) {
        StandardPackageImportRunItem item = new StandardPackageImportRunItem();
        item.setSeq(seq);
        item.setEntityType("ELEMENT");
        item.setEntityId(entityId);
        item.setAction(action);
        if (beforeImage != null) {
            try {
                item.setBeforeJson(objectMapper.writeValueAsString(beforeImage));
            } catch (Exception ex) {
                throw new IllegalStateException("before-image 序列化失败");
            }
        }
        return item;
    }

    private RowOutcome importRowInIsolatedTransaction(MetadataStandardUpsertRequest req) {
        if (rowTransactionTemplate != null) {
            return rowTransactionTemplate.execute(status -> importSingleRow(req));
        }
        return importSingleRow(req);
    }

    private RowOutcome importSingleRow(MetadataStandardUpsertRequest req) {
        Optional<MetadataStandard> existing = repository.findByFieldNameEnIgnoreCaseAndDomainIgnoreCase(
            req.getFieldNameEn(),
            req.getDomain()
        );
        if (existing.isPresent()) {
            MetadataStandard standard = existing.orElseThrow();
            DataStandardStatus status = Objects.requireNonNullElse(standard.getStatus(), DataStandardStatus.DRAFT);
            if (status == DataStandardStatus.ARCHIVED) {
                return RowOutcome.skipped(
                    req.getFieldNameEn() + " 导入失败：已归档的字段标准不可直接编辑，请先恢复为草稿后再修订"
                );
            }
            Map<String, Object> beforeImage = MetadataStandardCsvSupport.elementImage(standard);
            service.update(standard.getId(), req);
            return RowOutcome.updated(standard.getId().toString(), beforeImage);
        }
        var dto = service.create(req);
        return RowOutcome.created(String.valueOf(dto.getId()));
    }

    private String safeMessage(Exception ex) {
        String msg = ex.getMessage();
        return StringUtils.hasText(msg) ? msg : ex.getClass().getSimpleName();
    }

    private record RowOutcome(String action, String entityId, Map<String, Object> beforeImage, String errorMessage) {
        static RowOutcome created(String entityId) {
            return new RowOutcome("CREATE", entityId, null, null);
        }

        static RowOutcome updated(String entityId, Map<String, Object> beforeImage) {
            return new RowOutcome("UPDATE", entityId, beforeImage, null);
        }

        static RowOutcome skipped(String errorMessage) {
            return new RowOutcome(null, null, null, errorMessage);
        }

        boolean isSkipped() {
            return errorMessage != null;
        }
    }
}
