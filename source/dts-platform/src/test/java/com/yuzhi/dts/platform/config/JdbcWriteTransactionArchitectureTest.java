package com.yuzhi.dts.platform.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.asm.AnnotationVisitor;
import org.springframework.asm.ClassReader;
import org.springframework.asm.ClassVisitor;
import org.springframework.asm.FieldVisitor;
import org.springframework.asm.Handle;
import org.springframework.asm.MethodVisitor;
import org.springframework.asm.Opcodes;

/**
 * Static bytecode architecture check ensuring every non-private write path on the primary platform
 * {@code JdbcTemplate} / {@code NamedParameterJdbcTemplate} / {@code DataSource} is backed by a valid
 * read-write Spring transaction (cannot silently roll back under Hikari {@code auto-commit: false}).
 *
 * <p>Covers all packages under {@code com.yuzhi.dts.platform} (not only {@code repository}), including:
 * <ul>
 *   <li>Direct and intra-class indirect calls (including self-invocation and lambdas) to
 *       {@code JdbcTemplate} / {@code NamedParameterJdbcTemplate} {@code update}, {@code batchUpdate}, {@code execute}.</li>
 *   <li>PostgreSQL write/lock statements executed via {@code query*} ({@code INSERT/UPDATE/DELETE ... RETURNING},
 *       writable CTEs, {@code FOR UPDATE/SHARE}, {@code pg_*advisory_xact_lock}, {@code modeling_delete_models}).</li>
 *   <li>Direct {@code DataSource.getConnection()} write statements that lack explicit {@code Connection.commit()}
 *       (note: {@code @Transactional} alone does NOT enlist raw {@code dataSource.getConnection()}).</li>
 *   <li>Rejects {@code @Transactional(readOnly = true)} and non-transactional propagations
 *       ({@code SUPPORTS}, {@code NOT_SUPPORTED}, {@code NEVER}).</li>
 * </ul>
 */
class JdbcWriteTransactionArchitectureTest {

    private static final String BASE_PACKAGE_PATH = "com/yuzhi/dts/platform/";
    private static final String SPRING_TX_DESC = "Lorg/springframework/transaction/annotation/Transactional;";
    private static final String JAKARTA_TX_DESC = "Ljakarta/transaction/Transactional;";
    private static final String JDBC_TEMPLATE = "org/springframework/jdbc/core/JdbcTemplate";
    private static final String NAMED_JDBC_TEMPLATE = "org/springframework/jdbc/core/namedparam/NamedParameterJdbcTemplate";
    private static final String TX_TEMPLATE = "org/springframework/transaction/support/TransactionTemplate";
    private static final String TX_OPERATIONS = "org/springframework/transaction/support/TransactionOperations";
    private static final String TX_MANAGER = "org/springframework/transaction/PlatformTransactionManager";
    private static final String DATASOURCE = "javax/sql/DataSource";
    private static final String STATEMENT = "java/sql/Statement";
    private static final String PREPARED_STATEMENT = "java/sql/PreparedStatement";
    private static final String CALLABLE_STATEMENT = "java/sql/CallableStatement";
    private static final String CONNECTION = "java/sql/Connection";

    private static final Set<String> JDBC_WRITE_METHODS = Set.of("update", "batchUpdate", "execute");
    private static final Set<String> JDBC_QUERY_METHODS = Set.of(
        "query",
        "queryForObject",
        "queryForList",
        "queryForMap",
        "queryForRowSet",
        "queryForStream"
    );
    private static final Set<String> RAW_STMT_WRITE_METHODS = Set.of(
        "execute",
        "executeUpdate",
        "executeLargeUpdate",
        "executeBatch",
        "executeLargeBatch"
    );
    private static final Set<String> VALID_SPRING_PROPAGATIONS = Set.of("REQUIRED", "REQUIRES_NEW", "MANDATORY", "NESTED");
    private static final Set<String> VALID_JAKARTA_TX_TYPES = Set.of("REQUIRED", "REQUIRES_NEW", "MANDATORY");

    private static final Pattern SQL_WRITE_FOR_QUERY = Pattern.compile(
        "(?is)"
            + "(?:\\b(?:insert\\s+into|update\\s+[a-z0-9_.\"]+\\s+set|delete\\s+from|merge\\s+into)\\b[\\s\\S]*\\breturning\\b)"
            + "|(?:\\bmodeling_delete_models\\s*\\([^)]*(?:,\\s*true\\s*\\)|,\\s*array\\[[^\\]]+\\]::uuid\\[\\]\\s*\\)))"
    );

    private static final Pattern SQL_LOCK_FOR_QUERY = Pattern.compile(
        "(?is)"
            + "(?:\\bfor\\s+(?:no\\s+key\\s+update|update|key\\s+share|share)\\b)"
            + "|(?:\\bpg_(?:try_)?advisory_xact_lock(?:_shared)?\\s*\\()"
    );

    private static final Pattern SQL_RAW_STMT_WRITE = Pattern.compile(
        "(?is)\\b(?:insert\\s+into|update\\s+(?:[a-z0-9_.\"]+|\\?\\s*)\\s+set|delete\\s+from|merge\\s+into"
            + "|create\\s+(?:unlogged\\s+|temp\\s+|temporary\\s+|or\\s+replace\\s+)?(?:table|view|materialized|index|function)"
            + "|alter\\s+table|drop\\s+(?:table|view|materialized|index|function)|truncate\\s+table)\\b"
    );

    @Test
    void everyJdbcWriteEntryPointHasValidReadWriteTransaction() throws IOException {
        Path classesRoot = resolveMainClassesRoot();
        List<String> violations = new ArrayList<>();

        List<Path> classFiles;
        try (Stream<Path> walk = Files.walk(classesRoot.resolve(BASE_PACKAGE_PATH))) {
            classFiles = walk
                .filter(p -> p.toString().endsWith(".class"))
                .sorted(Comparator.comparing(Path::toString))
                .toList();
        }

        for (Path classFile : classFiles) {
            ClassInfo cls = parseClass(classFile);
            if (cls == null || cls.isInterface || cls.internalName.startsWith("com/yuzhi/dts/platform/config/JdbcWriteTransactionGuard")) {
                continue;
            }
            // Skip Liquibase/target-DB connection utilities that do not inject primary DataSource/JdbcTemplate
            boolean usesJdbcTemplate = cls.referencesJdbcTemplate;
            boolean usesPrimaryDataSource = cls.injectsDataSource && !cls.isExternalDataSourceHelper();
            if (!usesJdbcTemplate && !usesPrimaryDataSource) {
                continue;
            }

            checkClassViolations(cls, violations);
        }

        assertThat(violations)
            .withFailMessage(
                "Found %d JDBC write/lock entry point(s) without a valid read-write Spring transaction:\n%s",
                violations.size(),
                String.join("\n", violations)
            )
            .isEmpty();
    }

    private static Path resolveMainClassesRoot() {
        Path location = Path.of(
            JdbcWriteTransactionGuardDataSource.class.getProtectionDomain().getCodeSource().getLocation().getPath()
        );
        if (Files.isDirectory(location)) {
            return location;
        }
        return Path.of("target/classes");
    }

    private static void checkClassViolations(ClassInfo cls, List<String> violations) {
        for (MethodInfo method : cls.methods.values()) {
            if (!method.isEntryPoint()) {
                continue;
            }
            WriteEvidence evidence = collectUnprotectedWrites(cls, method);
            if (evidence.isEmpty()) {
                continue;
            }

            if (evidence.rawDataSourceWriteWithoutCommit) {
                violations.add(
                    formatClassName(cls.internalName) + "#" + method.name
                        + " [RAW_DATASOURCE_WRITE_NO_COMMIT: " + String.join(", ", evidence.reasons) + "]"
                );
                continue;
            }

            TxAnnotation effectiveTx = method.txAnnotation != null ? method.txAnnotation : cls.txAnnotation;
            if (effectiveTx == null) {
                violations.add(
                    formatClassName(cls.internalName) + "#" + method.name
                        + " [MISSING_TRANSACTIONAL: " + String.join(", ", evidence.reasons) + "]"
                );
            } else if (!effectiveTx.hasValidActivePropagation()) {
                violations.add(
                    formatClassName(cls.internalName) + "#" + method.name
                        + " [INVALID_TRANSACTIONAL(" + effectiveTx.describe() + "): " + String.join(", ", evidence.reasons) + "]"
                );
            } else if (evidence.hasWriteMutation && effectiveTx.readOnly) {
                violations.add(
                    formatClassName(cls.internalName) + "#" + method.name
                        + " [READ_ONLY_TRANSACTIONAL(" + effectiveTx.describe() + "): " + String.join(", ", evidence.reasons) + "]"
                );
            }
        }
    }

    private static WriteEvidence collectUnprotectedWrites(ClassInfo cls, MethodInfo entry) {
        WriteEvidence evidence = new WriteEvidence();
        if (entry.managesProgrammaticTx) {
            return evidence;
        }

        Deque<MethodInfo> queue = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        queue.add(entry);
        visited.add(entry.key());

        boolean anyRawGetConnection = false;
        boolean anyRawStatementWrite = false;
        boolean anyRawStatementUpdateCall = false;
        boolean anyConnectionCommit = false;
        Set<String> subgraphSql = new LinkedHashSet<>();

        while (!queue.isEmpty()) {
            MethodInfo current = queue.poll();
            if (current.managesProgrammaticTx) {
                continue;
            }

            if (!current.directJdbcWrites.isEmpty()) {
                evidence.hasWriteMutation = true;
                evidence.reasons.addAll(current.directJdbcWrites);
            }
            if (current.callsJdbcQuery) {
                Set<String> sqlCandidates = collectSqlStringsForMethod(cls, current);
                for (String sql : sqlCandidates) {
                    if (SQL_WRITE_FOR_QUERY.matcher(sql).find()) {
                        evidence.hasWriteMutation = true;
                        evidence.reasons.add("query*(" + JdbcWriteSqlClassifier.abbreviate(sql, 72) + ")");
                        break;
                    }
                    if (SQL_LOCK_FOR_QUERY.matcher(sql).find()) {
                        evidence.reasons.add("query*(" + JdbcWriteSqlClassifier.abbreviate(sql, 72) + ")");
                        break;
                    }
                }
            }
            if (current.usesRawDataSourceGetConnection) {
                anyRawGetConnection = true;
            }
            if (current.callsRawStatementWrite) {
                anyRawStatementWrite = true;
            }
            if (current.callsRawStatementUpdateOrBatch) {
                anyRawStatementUpdateCall = true;
            }
            if (current.callsConnectionCommit) {
                anyConnectionCommit = true;
            }
            subgraphSql.addAll(current.stringConstants);
            for (String field : current.readStaticFields) {
                List<String> fieldStrings = cls.staticFieldStrings.get(field);
                if (fieldStrings != null) {
                    subgraphSql.addAll(fieldStrings);
                }
            }

            for (String calleeKey : current.sameClassCalls) {
                if (current.txTemplateLambdaKeys.contains(calleeKey)) {
                    // Protected by a read-write TransactionTemplate.execute* call.
                    continue;
                }
                MethodInfo callee = cls.methods.get(calleeKey);
                if (callee != null && visited.add(calleeKey)) {
                    queue.add(callee);
                }
            }
        }

        if (anyRawGetConnection && anyRawStatementWrite && !anyConnectionCommit) {
            boolean hasWriteSql = subgraphSql.stream().anyMatch(s -> SQL_RAW_STMT_WRITE.matcher(s).find());
            if (anyRawStatementUpdateCall || hasWriteSql) {
                evidence.rawDataSourceWriteWithoutCommit = true;
                evidence.hasWriteMutation = true;
                evidence.reasons.add("DataSource.getConnection()+Statement.execute* without commit()");
            }
        }
        return evidence;
    }

    private static Set<String> collectSqlStringsForMethod(ClassInfo cls, MethodInfo method) {
        Set<String> result = new LinkedHashSet<>(method.stringConstants);
        for (String field : method.readStaticFields) {
            List<String> fieldStrings = cls.staticFieldStrings.get(field);
            if (fieldStrings != null) {
                result.addAll(fieldStrings);
            }
        }
        // Also collect strings from direct non-tx helper calls (e.g. SQL builder helpers in same class).
        Deque<MethodInfo> helperQueue = new ArrayDeque<>();
        Set<String> seen = new HashSet<>();
        seen.add(method.key());
        for (String calleeKey : method.sameClassCalls) {
            if (method.txTemplateLambdaKeys.contains(calleeKey)) {
                continue;
            }
            MethodInfo callee = cls.methods.get(calleeKey);
            if (callee != null && seen.add(calleeKey)) {
                helperQueue.add(callee);
            }
        }
        while (!helperQueue.isEmpty()) {
            MethodInfo helper = helperQueue.poll();
            result.addAll(helper.stringConstants);
            for (String field : helper.readStaticFields) {
                List<String> fieldStrings = cls.staticFieldStrings.get(field);
                if (fieldStrings != null) {
                    result.addAll(fieldStrings);
                }
            }
        }
        return result;
    }

    private static String formatClassName(String internalName) {
        return internalName.replace('/', '.');
    }

    private static ClassInfo parseClass(Path classFile) throws IOException {
        try (InputStream in = Files.newInputStream(classFile)) {
            ClassReader reader = new ClassReader(in);
            ClassInfo info = new ClassInfo();
            reader.accept(
                new ClassVisitor(Opcodes.ASM9) {
                    @Override
                    public void visit(
                        int version,
                        int access,
                        String name,
                        String signature,
                        String superName,
                        String[] interfaces
                    ) {
                        info.internalName = name;
                        info.isInterface = (access & Opcodes.ACC_INTERFACE) != 0;
                    }

                    @Override
                    public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                        if (SPRING_TX_DESC.equals(descriptor) || JAKARTA_TX_DESC.equals(descriptor)) {
                            TxAnnotation tx = new TxAnnotation(SPRING_TX_DESC.equals(descriptor));
                            info.txAnnotation = tx;
                            return new TxAnnotationVisitor(tx);
                        }
                        return null;
                    }

                    @Override
                    public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                        if (
                            ("L" + JDBC_TEMPLATE + ";").equals(descriptor)
                                || ("L" + NAMED_JDBC_TEMPLATE + ";").equals(descriptor)
                        ) {
                            info.referencesJdbcTemplate = true;
                        }
                        if (("L" + DATASOURCE + ";").equals(descriptor)) {
                            info.injectsDataSource = true;
                        }
                        if (value instanceof String s) {
                            info.staticFieldStrings.computeIfAbsent(name, ignored -> new ArrayList<>()).add(s);
                        }
                        return null;
                    }

                    @Override
                    public MethodVisitor visitMethod(
                        int access,
                        String name,
                        String descriptor,
                        String signature,
                        String[] exceptions
                    ) {
                        MethodInfo method = new MethodInfo(name, descriptor, access);
                        info.methods.put(method.key(), method);
                        return new MethodBodyAnalyzer(info, method);
                    }
                },
                ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES
            );
            return info;
        }
    }

    private static final class TxAnnotationVisitor extends AnnotationVisitor {

        private final TxAnnotation tx;

        TxAnnotationVisitor(TxAnnotation tx) {
            super(Opcodes.ASM9);
            this.tx = tx;
        }

        @Override
        public void visit(String name, Object value) {
            if ("readOnly".equals(name) && value instanceof Boolean b) {
                tx.readOnly = b;
            }
        }

        @Override
        public void visitEnum(String name, String descriptor, String value) {
            if ("propagation".equals(name) || "value".equals(name)) {
                tx.propagation = value;
            }
        }
    }

    private static final class MethodBodyAnalyzer extends MethodVisitor {

        private final ClassInfo cls;
        private final MethodInfo method;
        private String lastFieldLoaded;
        private String lastLambdaTargetKey;
        private final List<String> clinitPendingStrings = new ArrayList<>();
        private boolean sawTxManagerGetTx;
        private boolean sawTxManagerCommit;

        MethodBodyAnalyzer(ClassInfo cls, MethodInfo method) {
            super(Opcodes.ASM9);
            this.cls = cls;
            this.method = method;
        }

        @Override
        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            if (SPRING_TX_DESC.equals(descriptor) || JAKARTA_TX_DESC.equals(descriptor)) {
                TxAnnotation tx = new TxAnnotation(SPRING_TX_DESC.equals(descriptor));
                method.txAnnotation = tx;
                return new TxAnnotationVisitor(tx);
            }
            if (
                "Lorg/springframework/scheduling/annotation/Scheduled;".equals(descriptor)
                    || "Lorg/springframework/context/event/EventListener;".equals(descriptor)
                    || "Lorg/springframework/transaction/event/TransactionalEventListener;".equals(descriptor)
            ) {
                method.hasSpringCallbackAnnotation = true;
            }
            return null;
        }

        @Override
        public void visitLdcInsn(Object value) {
            if (value instanceof String s) {
                method.stringConstants.add(s);
                if ("<clinit>".equals(method.name)) {
                    clinitPendingStrings.add(s);
                }
            }
        }

        @Override
        public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
            if (opcode == Opcodes.GETSTATIC && cls.internalName.equals(owner)) {
                method.readStaticFields.add(name);
            }
            if (opcode == Opcodes.PUTSTATIC && cls.internalName.equals(owner) && "<clinit>".equals(method.name)) {
                if (!clinitPendingStrings.isEmpty()) {
                    cls.staticFieldStrings.computeIfAbsent(name, ignored -> new ArrayList<>()).addAll(clinitPendingStrings);
                    clinitPendingStrings.clear();
                }
            }
            if (opcode == Opcodes.GETFIELD || opcode == Opcodes.GETSTATIC) {
                lastFieldLoaded = name;
            }
        }

        @Override
        public void visitInvokeDynamicInsn(String name, String descriptor, Handle bsm, Object... bsmArgs) {
            for (Object arg : bsmArgs) {
                if (arg instanceof String s) {
                    method.stringConstants.add(s.replace("\u0001", " ? "));
                    if ("<clinit>".equals(method.name)) {
                        clinitPendingStrings.add(s.replace("\u0001", " ? "));
                    }
                } else if (arg instanceof Handle handle && cls.internalName.equals(handle.getOwner())) {
                    String targetKey = handle.getName() + handle.getDesc();
                    method.sameClassCalls.add(targetKey);
                    lastLambdaTargetKey = targetKey;
                }
            }
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
            if (JDBC_TEMPLATE.equals(owner) || NAMED_JDBC_TEMPLATE.equals(owner)) {
                cls.referencesJdbcTemplate = true;
                if (JDBC_WRITE_METHODS.contains(name)) {
                    method.directJdbcWrites.add(simpleOwner(owner) + "." + name);
                } else if (JDBC_QUERY_METHODS.contains(name)) {
                    method.callsJdbcQuery = true;
                }
            }

            if (DATASOURCE.equals(owner) && "getConnection".equals(name)) {
                method.usesRawDataSourceGetConnection = true;
            }
            if ((STATEMENT.equals(owner) || PREPARED_STATEMENT.equals(owner) || CALLABLE_STATEMENT.equals(owner))
                && RAW_STMT_WRITE_METHODS.contains(name)) {
                method.callsRawStatementWrite = true;
                if (!"execute".equals(name)) {
                    method.callsRawStatementUpdateOrBatch = true;
                }
            }
            if (CONNECTION.equals(owner) && "commit".equals(name)) {
                method.callsConnectionCommit = true;
            }

            if ((TX_TEMPLATE.equals(owner) || TX_OPERATIONS.equals(owner))
                && ("execute".equals(name) || "executeWithoutResult".equals(name))) {
                if (lastLambdaTargetKey != null && !isNonWriteTxTemplateField(lastFieldLoaded)) {
                    method.txTemplateLambdaKeys.add(lastLambdaTargetKey);
                }
                lastLambdaTargetKey = null;
            }

            if (TX_MANAGER.equals(owner)) {
                if ("getTransaction".equals(name)) {
                    sawTxManagerGetTx = true;
                } else if ("commit".equals(name)) {
                    sawTxManagerCommit = true;
                }
                if (sawTxManagerGetTx && sawTxManagerCommit) {
                    method.managesProgrammaticTx = true;
                }
            }

            if (cls.internalName.equals(owner) && !"<init>".equals(name) && !"<clinit>".equals(name)) {
                method.sameClassCalls.add(name + descriptor);
            }
        }

        private static boolean isNonWriteTxTemplateField(String fieldName) {
            if (fieldName == null) {
                return false;
            }
            String lower = fieldName.toLowerCase(Locale.ROOT);
            return lower.contains("nontransact") || lower.contains("readonly") || lower.contains("not_supported");
        }

        private static String simpleOwner(String internalOwner) {
            int idx = internalOwner.lastIndexOf('/');
            return idx >= 0 ? internalOwner.substring(idx + 1) : internalOwner;
        }
    }

    private static final class ClassInfo {

        String internalName;
        boolean isInterface;
        boolean referencesJdbcTemplate;
        boolean injectsDataSource;
        TxAnnotation txAnnotation;
        final Map<String, MethodInfo> methods = new LinkedHashMap<>();
        final Map<String, List<String>> staticFieldStrings = new HashMap<>();

        boolean isExternalDataSourceHelper() {
            return internalName.endsWith("/InceptorDataSourceRegistry")
                || internalName.endsWith("/HiveQueryGateway")
                || internalName.endsWith("/PostgresCatalogSyncService")
                || internalName.endsWith("/LiquibaseConfiguration");
        }
    }

    private static final class MethodInfo {

        final String name;
        final String descriptor;
        final int access;
        TxAnnotation txAnnotation;
        boolean hasSpringCallbackAnnotation;
        boolean managesProgrammaticTx;
        boolean callsJdbcQuery;
        boolean usesRawDataSourceGetConnection;
        boolean callsRawStatementWrite;
        boolean callsRawStatementUpdateOrBatch;
        boolean callsConnectionCommit;
        final Set<String> directJdbcWrites = new LinkedHashSet<>();
        final Set<String> sameClassCalls = new LinkedHashSet<>();
        final Set<String> txTemplateLambdaKeys = new HashSet<>();
        final List<String> stringConstants = new ArrayList<>();
        final Set<String> readStaticFields = new HashSet<>();

        MethodInfo(String name, String descriptor, int access) {
            this.name = name;
            this.descriptor = descriptor;
            this.access = access;
        }

        String key() {
            return name + descriptor;
        }

        boolean isEntryPoint() {
            if ("<init>".equals(name) || "<clinit>".equals(name)) {
                return false;
            }
            if ((access & (Opcodes.ACC_SYNTHETIC | Opcodes.ACC_BRIDGE | Opcodes.ACC_ABSTRACT)) != 0) {
                return false;
            }
            boolean isPrivate = (access & Opcodes.ACC_PRIVATE) != 0;
            return !isPrivate || hasSpringCallbackAnnotation;
        }

        boolean onlySelectOneRawExecute(Set<String> sqlCandidates) {
            return !sqlCandidates.isEmpty()
                && sqlCandidates.stream().allMatch(s -> {
                    String trimmed = s.trim().toUpperCase(Locale.ROOT);
                    return trimmed.isEmpty() || trimmed.startsWith("SELECT ") || !trimmed.contains(" ");
                });
        }
    }

    private static final class TxAnnotation {

        final boolean springAnnotation;
        boolean readOnly;
        String propagation;

        TxAnnotation(boolean springAnnotation) {
            this.springAnnotation = springAnnotation;
            this.propagation = "REQUIRED";
        }

        boolean hasValidActivePropagation() {
            if (springAnnotation) {
                return VALID_SPRING_PROPAGATIONS.contains(propagation);
            }
            return VALID_JAKARTA_TX_TYPES.contains(propagation);
        }

        String describe() {
            return "propagation=" + propagation + ", readOnly=" + readOnly;
        }
    }

    private static final class WriteEvidence {

        final Set<String> reasons = new LinkedHashSet<>();
        boolean hasWriteMutation;
        boolean rawDataSourceWriteWithoutCommit;

        boolean isEmpty() {
            return reasons.isEmpty() && !rawDataSourceWriteWithoutCommit;
        }
    }
}
