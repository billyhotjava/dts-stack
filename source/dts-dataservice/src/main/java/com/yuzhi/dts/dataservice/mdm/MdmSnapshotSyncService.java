package com.yuzhi.dts.dataservice.mdm;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.dataservice.config.DataserviceProperties;
import com.yuzhi.dts.dataservice.mdm.AdminOpenMdmClient.SyncFailure;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * F4/T01: pulls the dts-admin internal export and replaces the local snapshot as a whole.
 * Any failure keeps the previous snapshot, so the open API keeps serving the last good data.
 */
@Service
public class MdmSnapshotSyncService {

    private static final Logger log = LoggerFactory.getLogger(MdmSnapshotSyncService.class);
    public static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    public static final DateTimeFormatter WIRE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Set<String> DEPT_STATUSES = Set.of("0", "1");
    private static final Set<String> SECURITY_LEVELS = Set.of("0", "1", "2");

    public enum Outcome {
        REPLACED,
        UNCHANGED,
        FAILED,
    }

    private final AdminOpenMdmClient client;
    private final MdmSnapshotRepository repository;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final DataserviceProperties properties;
    private final Clock clock;
    private final ReentrantLock runLock = new ReentrantLock();

    public MdmSnapshotSyncService(
        AdminOpenMdmClient client,
        MdmSnapshotRepository repository,
        TransactionTemplate transactionTemplate,
        ObjectMapper objectMapper,
        DataserviceProperties properties,
        Clock clock
    ) {
        this.client = client;
        this.repository = repository;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.clock = clock;
    }

    /** Scheduled entry point; overlapping runs are skipped. */
    public void syncAll() {
        if (!runLock.tryLock()) {
            log.info("event=mdm_sync_skipped reason=previous_run_active");
            return;
        }
        try {
            syncDepts();
            syncUsers();
        } finally {
            runLock.unlock();
        }
    }

    public Outcome syncDepts() {
        return sync(
            MdmDataset.DEPTS,
            client::fetchDepts,
            MdmSnapshotSyncService::validateDept,
            MdmDept::deptCode,
            (resp) -> repository.replaceDepts(resp.items(), resp.asOf(), resp.sha256(), resp.now())
        );
    }

    public Outcome syncUsers() {
        return sync(
            MdmDataset.USERS,
            client::fetchUsers,
            MdmSnapshotSyncService::validateUser,
            MdmUser::userCode,
            (resp) -> repository.replaceUsers(resp.items(), resp.asOf(), resp.sha256(), resp.now())
        );
    }

    private <T> Outcome sync(
        MdmDataset dataset,
        Supplier<MdmExportResponse<T>> fetcher,
        Function<T, String> itemValidator,
        Function<T, String> keyOf,
        Consumer<Accepted<T>> replacer
    ) {
        Instant now = clock.instant();
        try {
            MdmExportResponse<T> response = fetcher.get();
            Instant asOf = validateEnvelope(response);
            List<T> items = response.items();
            validateItems(items, itemValidator, keyOf);
            SnapshotState previous = repository.findState(dataset).orElse(null);
            guardShrink(previous, items.size());
            String sha256 = sha256(items);
            if (previous != null && previous.everSynced() && sha256.equals(previous.payloadSha256())) {
                repository.markUnchanged(dataset, asOf, now);
                log.debug("event=mdm_sync_unchanged dataset={} rows={}", dataset.key(), items.size());
                return Outcome.UNCHANGED;
            }
            Accepted<T> accepted = new Accepted<>(items, asOf, sha256, now);
            transactionTemplate.executeWithoutResult(status -> replacer.accept(accepted));
            log.info("event=mdm_sync_replaced dataset={} rows={} asOf={}", dataset.key(), items.size(), asOf);
            return Outcome.REPLACED;
        } catch (SyncFailure failure) {
            log.warn("event=mdm_sync_failed dataset={} reason={}", dataset.key(), failure.code());
            recordFailure(dataset, failure.code(), now);
            return Outcome.FAILED;
        } catch (DataAccessException ex) {
            log.error("event=mdm_sync_failed dataset={} reason=DB_ERROR cause={}", dataset.key(), ex.getClass().getSimpleName());
            recordFailure(dataset, "DB_ERROR", now);
            return Outcome.FAILED;
        }
    }

    private void recordFailure(MdmDataset dataset, String code, Instant now) {
        try {
            repository.markFailure(dataset, code, now);
        } catch (DataAccessException ex) {
            log.error("event=mdm_sync_state_write_failed dataset={} cause={}", dataset.key(), ex.getClass().getSimpleName());
        }
    }

    private Instant validateEnvelope(MdmExportResponse<?> response) {
        if (response == null) {
            throw new SyncFailure("EMPTY_BODY");
        }
        if (!MdmExportResponse.SUPPORTED_VERSION.equals(response.version())) {
            throw new SyncFailure("UNSUPPORTED_VERSION");
        }
        if (response.items() == null || response.count() == null || response.count() != response.items().size()) {
            throw new SyncFailure("COUNT_MISMATCH");
        }
        if (response.generatedAt() == null) {
            throw new SyncFailure("INVALID_GENERATED_AT");
        }
        try {
            return LocalDateTime.parse(response.generatedAt(), WIRE_TIME).atZone(BEIJING).toInstant();
        } catch (DateTimeParseException ex) {
            throw new SyncFailure("INVALID_GENERATED_AT");
        }
    }

    private static <T> void validateItems(List<T> items, Function<T, String> validator, Function<T, String> keyOf) {
        Set<String> keys = new HashSet<>(Math.max(16, items.size() * 2));
        for (T item : items) {
            if (item == null) {
                throw new SyncFailure("INVALID_ITEM:null");
            }
            String key = keyOf.apply(item);
            if (key == null || key.isBlank()) {
                throw new SyncFailure("INVALID_ITEM:blank_key");
            }
            if (!keys.add(key)) {
                throw new SyncFailure("DUPLICATE_KEY");
            }
            String problem = validator.apply(item);
            if (problem != null) {
                throw new SyncFailure("INVALID_ITEM:" + problem);
            }
        }
    }

    static String validateDept(MdmDept dept) {
        if (!DEPT_STATUSES.contains(dept.status())) {
            return "dept_status";
        }
        if (dept.type() == null || dept.type().isBlank()) {
            return "dept_type";
        }
        return null;
    }

    static String validateUser(MdmUser user) {
        if (user.status() == null || (user.status() != 0 && user.status() != 1)) {
            return "user_status";
        }
        if (!SECURITY_LEVELS.contains(user.securityLevel())) {
            return "user_security_level";
        }
        return null;
    }

    private void guardShrink(SnapshotState previous, int incoming) {
        if (previous == null || previous.rowCount() == null || previous.rowCount() <= 0) {
            return;
        }
        double ratio = properties.getMdm().getMinRetainRatio();
        if (ratio > 0 && incoming < previous.rowCount() * ratio) {
            throw new SyncFailure("ROW_COUNT_DROP:" + incoming + "/" + previous.rowCount());
        }
    }

    private String sha256(List<?> items) {
        try {
            byte[] canonical = objectMapper.writeValueAsBytes(items);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical));
        } catch (JsonProcessingException | NoSuchAlgorithmException ex) {
            throw new SyncFailure("HASH_FAILED");
        }
    }

    /** A validated payload ready to replace the snapshot. */
    public record Accepted<T>(List<T> items, Instant asOf, String sha256, Instant now) {
        public Accepted {
            Objects.requireNonNull(items);
        }
    }

    public static String formatWireTime(Instant instant) {
        return instant == null ? null : WIRE_TIME.format(instant.atZone(BEIJING));
    }
}
