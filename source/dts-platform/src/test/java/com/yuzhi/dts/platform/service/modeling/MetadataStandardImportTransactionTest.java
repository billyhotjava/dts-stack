package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.modeling.DataStandardStatus;
import com.yuzhi.dts.platform.domain.modeling.MetadataStandard;
import com.yuzhi.dts.platform.domain.modeling.MetadataStandardVersion;
import com.yuzhi.dts.platform.domain.modeling.StandardPackageImportRun;
import com.yuzhi.dts.platform.domain.modeling.StandardPackageImportRunItem;
import com.yuzhi.dts.platform.repository.modeling.MetadataStandardRepository;
import com.yuzhi.dts.platform.repository.modeling.MetadataStandardVersionRepository;
import com.yuzhi.dts.platform.repository.modeling.StandardPackageImportRunItemRepository;
import com.yuzhi.dts.platform.repository.modeling.StandardPackageImportRunRepository;
import com.yuzhi.dts.platform.service.modeling.dto.MetadataStandardImportResultDto;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.SmartTransactionObject;
import org.springframework.web.server.ResponseStatusException;

@SpringJUnitConfig(MetadataStandardImportTransactionTest.Config.class)
class MetadataStandardImportTransactionTest {

    @Autowired
    private OuterResourceFacade outerResourceFacade;

    @Autowired
    private MetadataStandardImportService importService;

    @Autowired
    private MetadataStandardService metadataStandardService;

    @Autowired
    private RecordingSmartTransactionManager transactionManager;

    @Autowired
    private InMemoryStore store;

    @BeforeEach
    void setUp() {
        store.reset();
        transactionManager.reset();
    }

    @Test
    @DisplayName("Spring proxy: archived-only import returns skipped=1 without UnexpectedRollbackException")
    void archivedOnlyImportCommitsOuterTransactionWithoutUnexpectedRollbackException() {
        assertThat(AopUtils.isCglibProxy(outerResourceFacade)).isTrue();
        assertThat(AopUtils.isCglibProxy(importService)).isTrue();
        assertThat(AopUtils.isCglibProxy(metadataStandardService)).isTrue();

        MetadataStandard archived = new MetadataStandard();
        archived.setId(UUID.randomUUID());
        archived.setFieldNameCn("已归档字段");
        archived.setFieldNameEn("archived_col");
        archived.setDataType("VARCHAR");
        archived.setDataLength(32);
        archived.setNullable(false);
        archived.setDomain("交易域");
        archived.setDescription("归档字段");
        archived.setSourceSystem("OMS");
        archived.setStatus(DataStandardStatus.ARCHIVED);
        archived.setVersion(3);
        store.seedStandard(archived);

        String csv =
            "field_name_cn,field_name_en,data_type,data_length,nullable,domain,description,source_system\n" +
            "已归档字段,archived_col,VARCHAR,64,N,交易域,尝试更新归档行,OMS\n";
        MockMultipartFile file = new MockMultipartFile("file", "archived-only.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));

        MetadataStandardImportResultDto result = outerResourceFacade.importStandards(file);

        assertThat(result.getTotalRows()).isEqualTo(1);
        assertThat(result.getCreated()).isZero();
        assertThat(result.getUpdated()).isZero();
        assertThat(result.getSkipped()).isEqualTo(1);
        assertThat(result.getErrors()).singleElement().asString().contains("archived_col");
        assertThat(store.committedRuns).isEmpty();
        assertThat(store.committedRunItems).isEmpty();
        assertThat(transactionManager.outerSetRollbackOnlyCount).isZero();
        assertThat(transactionManager.committedCount).isGreaterThanOrEqualTo(1);
    }

    @Test
    @DisplayName("Spring proxy: mixed batch isolates row failures and commits valid rows and runItems")
    void mixedBatchCommitsValidRowsAndRunItemsWithoutUnexpectedRollbackExceptionWhenRowFails() {
        MetadataStandard archived = new MetadataStandard();
        archived.setId(UUID.randomUUID());
        archived.setFieldNameCn("已归档字段");
        archived.setFieldNameEn("archived_col");
        archived.setDataType("VARCHAR");
        archived.setDataLength(32);
        archived.setNullable(false);
        archived.setDomain("交易域");
        archived.setDescription("归档字段");
        archived.setSourceSystem("OMS");
        archived.setStatus(DataStandardStatus.ARCHIVED);
        archived.setVersion(3);
        store.seedStandard(archived);

        MetadataStandard active = new MetadataStandard();
        active.setId(UUID.randomUUID());
        active.setFieldNameCn("旧有效字段");
        active.setFieldNameEn("active_col");
        active.setDataType("VARCHAR");
        active.setDataLength(16);
        active.setNullable(false);
        active.setDomain("交易域");
        active.setDescription("有效字段");
        active.setSourceSystem("OMS");
        active.setStatus(DataStandardStatus.ACTIVE);
        active.setVersion(2);
        store.seedStandard(active);

        String csv =
            "field_name_cn,field_name_en,data_type,data_length,nullable,domain,description,source_system\n" +
            "新增字段,new_col,VARCHAR,32,N,交易域,新增行,OMS\n" +
            "已归档字段,archived_col,VARCHAR,64,N,交易域,归档跳过,OMS\n" +
            "冲突失败字段,failing_create_col,VARCHAR,32,N,交易域,触发service.create异常,OMS\n" +
            "新有效字段,active_col,VARCHAR,64,N,交易域,更新有效行,OMS\n";
        MockMultipartFile file = new MockMultipartFile("file", "mixed.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));

        MetadataStandardImportResultDto result = outerResourceFacade.importStandards(file);

        assertThat(result.getTotalRows()).isEqualTo(4);
        assertThat(result.getCreated()).isEqualTo(1);
        assertThat(result.getUpdated()).isEqualTo(1);
        assertThat(result.getSkipped()).isEqualTo(2);
        assertThat(result.getErrors()).hasSize(2);
        assertThat(result.getErrors().get(0)).contains("archived_col");
        assertThat(result.getErrors().get(1)).contains("failing_create_col");

        // Valid CREATE + valid UPDATE committed; failed/archived rows rolled back or skipped
        assertThat(store.committedStandards.values())
            .extracting(MetadataStandard::getFieldNameEn)
            .contains("new_col", "active_col", "archived_col")
            .doesNotContain("failing_create_col");
        assertThat(store.committedStandards.get(active.getId()).getFieldNameCn()).isEqualTo("新有效字段");
        assertThat(store.committedStandards.get(active.getId()).getVersion()).isEqualTo(3);
        assertThat(store.committedStandards.get(archived.getId()).getFieldNameCn()).isEqualTo("已归档字段");
        assertThat(store.committedStandards.get(archived.getId()).getVersion()).isEqualTo(3);

        assertThat(store.committedRuns).hasSize(1);
        assertThat(store.committedRunItems).hasSize(2);
        assertThat(store.committedRunItems.get(0).getSeq()).isEqualTo(1);
        assertThat(store.committedRunItems.get(0).getAction()).isEqualTo("CREATE");
        assertThat(store.committedRunItems.get(1).getSeq()).isEqualTo(2);
        assertThat(store.committedRunItems.get(1).getAction()).isEqualTo("UPDATE");
        assertThat(store.committedRunItems.get(1).getEntityId()).isEqualTo(active.getId().toString());
        assertThat(store.committedRunItems.get(1).getBeforeJson()).contains("\"status\":\"ACTIVE\"").contains("旧有效字段");
        assertThat(transactionManager.outerSetRollbackOnlyCount).isZero();
    }

    @Test
    @DisplayName("MetadataStandardService.recordSnapshot is public for Spring CGLIB proxy invocation")
    void recordSnapshotIsPublicAndInvocableThroughSpringProxy() throws Exception {
        Method method = MetadataStandardService.class.getMethod(
            "recordSnapshot",
            MetadataStandard.class,
            String.class,
            String.class
        );
        assertThat(Modifier.isPublic(method.getModifiers())).isTrue();

        MetadataStandard entity = new MetadataStandard();
        entity.setId(UUID.randomUUID());
        entity.setFieldNameCn("快照字段");
        entity.setFieldNameEn("snap_col");
        entity.setDataType("VARCHAR");
        entity.setDomain("交易域");
        entity.setDescription("快照测试");
        entity.setStatus(DataStandardStatus.ACTIVE);
        entity.setVersion(2);

        metadataStandardService.recordSnapshot(entity, "ROLLBACK", "标准包导入回滚还原");
        assertThat(store.committedVersions)
            .singleElement()
            .satisfies(v -> {
                assertThat(v.getStandardId()).isEqualTo(entity.getId());
                assertThat(v.getActionType()).isEqualTo("ROLLBACK");
            });
    }

    @Configuration
    @EnableTransactionManagement(proxyTargetClass = true)
    @Import({ MetadataStandardService.class, MetadataStandardImportService.class })
    static class Config {

        @Bean
        InMemoryStore inMemoryStore() {
            return new InMemoryStore();
        }

        @Bean
        RecordingSmartTransactionManager transactionManager(InMemoryStore store) {
            return new RecordingSmartTransactionManager(store);
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        ModelingAssetReferenceService modelingAssetReferenceService() {
            return mock(ModelingAssetReferenceService.class);
        }

        @Bean
        MetadataStandardRepository metadataStandardRepository(InMemoryStore store) {
            MetadataStandardRepository repo = mock(MetadataStandardRepository.class);
            when(repo.findByFieldNameEnIgnoreCaseAndDomainIgnoreCase(anyString(), anyString()))
                .thenAnswer(inv -> store.findByFieldAndDomain(inv.getArgument(0), inv.getArgument(1)));
            when(repo.findById(any(UUID.class))).thenAnswer(inv -> store.findStandardById(inv.getArgument(0)));
            when(repo.save(any(MetadataStandard.class))).thenAnswer(inv -> store.saveStandard(inv.getArgument(0)));
            return repo;
        }

        @Bean
        MetadataStandardVersionRepository metadataStandardVersionRepository(InMemoryStore store) {
            MetadataStandardVersionRepository repo = mock(MetadataStandardVersionRepository.class);
            when(repo.save(any(MetadataStandardVersion.class))).thenAnswer(inv -> store.saveVersion(inv.getArgument(0)));
            return repo;
        }

        @Bean
        StandardPackageImportRunRepository runRepository(InMemoryStore store) {
            StandardPackageImportRunRepository repo = mock(StandardPackageImportRunRepository.class);
            when(repo.save(any(StandardPackageImportRun.class))).thenAnswer(inv -> store.saveRun(inv.getArgument(0)));
            return repo;
        }

        @Bean
        StandardPackageImportRunItemRepository runItemRepository(InMemoryStore store) {
            StandardPackageImportRunItemRepository repo = mock(StandardPackageImportRunItemRepository.class);
            when(repo.saveAll(any())).thenAnswer(inv -> store.saveRunItems(inv.getArgument(0)));
            return repo;
        }

        @Bean
        OuterResourceFacade outerResourceFacade(MetadataStandardImportService importService) {
            return new OuterResourceFacade(importService);
        }
    }

    @Transactional
    public static class OuterResourceFacade {

        private final MetadataStandardImportService importService;

        public OuterResourceFacade(MetadataStandardImportService importService) {
            this.importService = importService;
        }

        public MetadataStandardImportResultDto importStandards(MockMultipartFile file) {
            return importService.importFile(file);
        }
    }

    static final class InMemoryStore {

        final Map<UUID, MetadataStandard> committedStandards = new LinkedHashMap<>();
        final List<MetadataStandardVersion> committedVersions = new ArrayList<>();
        final List<StandardPackageImportRun> committedRuns = new ArrayList<>();
        final List<StandardPackageImportRunItem> committedRunItems = new ArrayList<>();
        private final Deque<TxBuffer> txStack = new ArrayDeque<>();

        void reset() {
            committedStandards.clear();
            committedVersions.clear();
            committedRuns.clear();
            committedRunItems.clear();
            txStack.clear();
        }

        void seedStandard(MetadataStandard entity) {
            committedStandards.put(entity.getId(), copyStandard(entity));
        }

        void pushBuffer(TxBuffer buffer) {
            txStack.push(buffer);
        }

        void popBuffer(TxBuffer buffer) {
            txStack.remove(buffer);
        }

        void commitBuffer(TxBuffer buffer) {
            for (Map.Entry<UUID, MetadataStandard> entry : buffer.standards.entrySet()) {
                committedStandards.put(entry.getKey(), copyStandard(entry.getValue()));
            }
            committedVersions.addAll(buffer.versions);
            committedRuns.addAll(buffer.runs);
            committedRunItems.addAll(buffer.runItems);
        }

        Optional<MetadataStandard> findByFieldAndDomain(String fieldNameEn, String domain) {
            Map<UUID, MetadataStandard> view = effectiveStandards();
            return view
                .values()
                .stream()
                .filter(s ->
                    s.getFieldNameEn() != null &&
                    s.getFieldNameEn().equalsIgnoreCase(fieldNameEn) &&
                    s.getDomain() != null &&
                    s.getDomain().equalsIgnoreCase(domain)
                )
                .map(InMemoryStore::copyStandard)
                .findFirst();
        }

        Optional<MetadataStandard> findStandardById(UUID id) {
            MetadataStandard found = effectiveStandards().get(id);
            return found == null ? Optional.empty() : Optional.of(copyStandard(found));
        }

        MetadataStandard saveStandard(MetadataStandard entity) {
            if ("failing_create_col".equalsIgnoreCase(entity.getFieldNameEn())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "模拟数据元创建冲突");
            }
            if (entity.getId() == null) {
                entity.setId(UUID.randomUUID());
            }
            MetadataStandard copy = copyStandard(entity);
            TxBuffer current = txStack.peek();
            if (current != null) {
                current.standards.put(copy.getId(), copy);
            } else {
                committedStandards.put(copy.getId(), copy);
            }
            return copyStandard(copy);
        }

        MetadataStandardVersion saveVersion(MetadataStandardVersion version) {
            if (version.getId() == null) {
                version.setId(UUID.randomUUID());
            }
            TxBuffer current = txStack.peek();
            if (current != null) {
                current.versions.add(version);
            } else {
                committedVersions.add(version);
            }
            return version;
        }

        StandardPackageImportRun saveRun(StandardPackageImportRun run) {
            if (run.getId() == null) {
                run.setId(UUID.randomUUID());
            }
            TxBuffer current = txStack.peek();
            if (current != null) {
                current.runs.add(run);
            } else {
                committedRuns.add(run);
            }
            return run;
        }

        List<StandardPackageImportRunItem> saveRunItems(Iterable<StandardPackageImportRunItem> items) {
            List<StandardPackageImportRunItem> list = new ArrayList<>();
            for (StandardPackageImportRunItem item : items) {
                if (item.getId() == null) {
                    item.setId(UUID.randomUUID());
                }
                list.add(item);
            }
            TxBuffer current = txStack.peek();
            if (current != null) {
                current.runItems.addAll(list);
            } else {
                committedRunItems.addAll(list);
            }
            return list;
        }

        private Map<UUID, MetadataStandard> effectiveStandards() {
            Map<UUID, MetadataStandard> merged = new LinkedHashMap<>(committedStandards);
            TxBuffer current = txStack.peek();
            if (current != null) {
                merged.putAll(current.standards);
            }
            return merged;
        }

        private static MetadataStandard copyStandard(MetadataStandard src) {
            MetadataStandard copy = new MetadataStandard();
            copy.setId(src.getId());
            copy.setFieldNameCn(src.getFieldNameCn());
            copy.setFieldNameEn(src.getFieldNameEn());
            copy.setDataType(src.getDataType());
            copy.setDataLength(src.getDataLength());
            copy.setDataPrecision(src.getDataPrecision());
            copy.setDataScale(src.getDataScale());
            copy.setNullable(src.getNullable());
            copy.setDomain(src.getDomain());
            copy.setDescription(src.getDescription());
            copy.setSourceSystem(src.getSourceSystem());
            copy.setCodeSet(src.getCodeSet());
            copy.setDefaultValue(src.getDefaultValue());
            copy.setIsPk(src.getIsPk());
            copy.setSecurityLevel(src.getSecurityLevel());
            copy.setStatus(src.getStatus());
            copy.setVersion(src.getVersion());
            return copy;
        }
    }

    static final class TxBuffer {
        final Map<UUID, MetadataStandard> standards = new LinkedHashMap<>();
        final List<MetadataStandardVersion> versions = new ArrayList<>();
        final List<StandardPackageImportRun> runs = new ArrayList<>();
        final List<StandardPackageImportRunItem> runItems = new ArrayList<>();
    }

    static final class RecordingSmartTransactionManager extends AbstractPlatformTransactionManager {

        private final InMemoryStore store;
        private final Deque<TxFrame> activeStack = new ArrayDeque<>();
        private int suspendedCount;
        int committedCount;
        int outerSetRollbackOnlyCount;

        RecordingSmartTransactionManager(InMemoryStore store) {
            this.store = store;
            setGlobalRollbackOnParticipationFailure(true);
        }

        void reset() {
            activeStack.clear();
            suspendedCount = 0;
            committedCount = 0;
            outerSetRollbackOnlyCount = 0;
        }

        @Override
        protected Object doGetTransaction() {
            return new TxObject(activeStack.peek());
        }

        @Override
        protected boolean isExistingTransaction(Object transaction) {
            return ((TxObject) transaction).existing != null;
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            TxObject tx = (TxObject) transaction;
            boolean isOuter = activeStack.isEmpty() && suspendedCount == 0;
            TxFrame frame = new TxFrame(isOuter, new TxBuffer());
            tx.frame = frame;
            activeStack.push(frame);
            store.pushBuffer(frame.buffer);
        }

        @Override
        protected Object doSuspend(Object transaction) {
            TxFrame suspended = activeStack.pop();
            suspendedCount++;
            store.popBuffer(suspended.buffer);
            return suspended;
        }

        @Override
        protected void doResume(Object transaction, Object suspendedResources) {
            TxFrame resumed = (TxFrame) suspendedResources;
            suspendedCount--;
            activeStack.push(resumed);
            store.pushBuffer(resumed.buffer);
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            TxFrame frame = ((TxObject) status.getTransaction()).activeFrame();
            store.commitBuffer(frame.buffer);
            committedCount++;
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            // Discard staged writes in frame.buffer
        }

        @Override
        protected void doSetRollbackOnly(DefaultTransactionStatus status) {
            TxFrame frame = ((TxObject) status.getTransaction()).activeFrame();
            frame.rollbackOnly = true;
            if (frame.isOuter) {
                outerSetRollbackOnlyCount++;
            }
        }

        @Override
        protected void doCleanupAfterCompletion(Object transaction) {
            TxObject tx = (TxObject) transaction;
            if (tx.frame != null) {
                activeStack.remove(tx.frame);
                store.popBuffer(tx.frame.buffer);
                tx.frame = null;
            }
        }

        private static final class TxFrame {
            final boolean isOuter;
            final TxBuffer buffer;
            boolean rollbackOnly;

            TxFrame(boolean isOuter, TxBuffer buffer) {
                this.isOuter = isOuter;
                this.buffer = buffer;
            }
        }

        private static final class TxObject implements SmartTransactionObject {
            final TxFrame existing;
            TxFrame frame;

            TxObject(TxFrame existing) {
                this.existing = existing;
            }

            TxFrame activeFrame() {
                return frame != null ? frame : existing;
            }

            @Override
            public boolean isRollbackOnly() {
                TxFrame active = activeFrame();
                return active != null && active.rollbackOnly;
            }

            @Override
            public void flush() {}
        }
    }
}
