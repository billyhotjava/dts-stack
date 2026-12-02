package com.yuzhi.dts.platform.service.modeling;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Contract for the modeling subject-domain ledger. Aligned with DataWorks: a subject domain
 * organizes a data mart by analysis perspective (application-side chain
 * 业务分类 → 数据集市 → 主题域), with optional multi-level hierarchy
 * (SUBJECT_DOMAIN → BUSINESS_OBJECT → ANALYSIS_SUBJECT).
 */
public final class SubjectDomainContract {

    private static final Pattern CODE = Pattern.compile("^[A-Z][A-Z0-9_]{1,63}$");

    private SubjectDomainContract() {}

    public enum Status {
        DRAFT,
        CURRENT,
        RETIRED,
    }

    public enum NodeType {
        SUBJECT_DOMAIN,
        BUSINESS_OBJECT,
        ANALYSIS_SUBJECT;

        public static final NodeType DEFAULT = ANALYSIS_SUBJECT;

        /** Parses a node type string, defaulting to {@link #ANALYSIS_SUBJECT} when blank, or null if invalid. */
        public static NodeType parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return DEFAULT;
            }
            String normalized = raw.trim().toUpperCase(Locale.ROOT);
            for (NodeType candidate : values()) {
                if (candidate.name().equals(normalized)) {
                    return candidate;
                }
            }
            return null;
        }

        public static boolean isValid(String raw) {
            return raw == null || raw.isBlank() || parse(raw) != null;
        }
    }

    public record FieldIssue(String field, String code, String message) {}

    public record CreateCommand(
        String code,
        String name,
        String purpose,
        UUID martId,
        String idempotencyKey,
        UUID parentId,
        String nodeType
    ) {
        public CreateCommand {
            code = trimToNull(code);
            name = trimToNull(name);
            purpose = trimToNull(purpose);
            idempotencyKey = trimToNull(idempotencyKey);
            nodeType = trimToNull(nodeType);
        }

        public CreateCommand(String code, String name, String purpose, UUID martId, String idempotencyKey) {
            this(code, name, purpose, martId, idempotencyKey, null, null);
        }
    }

    public record UpdateCommand(String name, String purpose, UUID martId, UUID parentId, String nodeType) {
        public UpdateCommand {
            name = trimToNull(name);
            purpose = trimToNull(purpose);
            nodeType = trimToNull(nodeType);
        }

        public UpdateCommand(String name, String purpose, UUID martId) {
            this(name, purpose, martId, null, null);
        }
    }

    public record View(
        UUID id,
        String code,
        String name,
        String purpose,
        UUID martId,
        UUID parentId,
        NodeType nodeType,
        Status status,
        int revision,
        String checksum,
        Instant createdAt,
        Instant updatedAt
    ) {
        public View {
            purpose = trimToNull(purpose);
            nodeType = nodeType == null ? NodeType.DEFAULT : nodeType;
        }

        public View(
            UUID id,
            String code,
            String name,
            String purpose,
            UUID martId,
            Status status,
            int revision,
            String checksum,
            Instant createdAt,
            Instant updatedAt
        ) {
            this(id, code, name, purpose, martId, null, NodeType.DEFAULT, status, revision, checksum, createdAt, updatedAt);
        }
    }

    public record TreeNode(
        UUID id,
        String code,
        String name,
        String purpose,
        UUID martId,
        UUID parentId,
        NodeType nodeType,
        Status status,
        int revision,
        String checksum,
        Instant createdAt,
        Instant updatedAt,
        int depth,
        List<TreeNode> children
    ) {
        public TreeNode {
            purpose = trimToNull(purpose);
            nodeType = nodeType == null ? NodeType.DEFAULT : nodeType;
            children = children == null ? List.of() : List.copyOf(children);
        }

        public static TreeNode from(View view, int depth, List<TreeNode> children) {
            return new TreeNode(
                view.id(),
                view.code(),
                view.name(),
                view.purpose(),
                view.martId(),
                view.parentId(),
                view.nodeType(),
                view.status(),
                view.revision(),
                view.checksum(),
                view.createdAt(),
                view.updatedAt(),
                depth,
                children
            );
        }
    }

    public record ExpectedVersion(UUID id, int revision, String checksum) {}

    public static List<FieldIssue> validateCreate(CreateCommand command) {
        if (command == null) {
            return List.of(new FieldIssue("command", "SUBJECT_DOMAIN_REQUEST_REQUIRED", "Subject domain request is required"));
        }
        List<FieldIssue> issues = validateBusinessFields(
            command.code(),
            command.name(),
            command.purpose(),
            command.martId(),
            command.nodeType()
        );
        if (isBlank(command.code())) {
            issues.add(0, new FieldIssue("code", "SUBJECT_DOMAIN_CODE_REQUIRED", "Code is required"));
        }
        if (isBlank(command.idempotencyKey())) {
            issues.add(new FieldIssue("idempotencyKey", "SUBJECT_DOMAIN_IDEMPOTENCY_KEY_REQUIRED", "Idempotency key is required"));
        }
        return List.copyOf(issues);
    }

    public static List<FieldIssue> validateUpdate(UpdateCommand command) {
        if (command == null) {
            return List.of(new FieldIssue("command", "SUBJECT_DOMAIN_REQUEST_REQUIRED", "Subject domain request is required"));
        }
        return List.copyOf(validateBusinessFields(null, command.name(), command.purpose(), command.martId(), command.nodeType()));
    }

    private static List<FieldIssue> validateBusinessFields(
        String code,
        String name,
        String purpose,
        UUID martId,
        String nodeType
    ) {
        List<FieldIssue> issues = new ArrayList<>();
        if (!isBlank(code) && !CODE.matcher(code).matches()) {
            issues.add(new FieldIssue("code", "SUBJECT_DOMAIN_CODE_INVALID", "Code must use upper-case letters, digits and underscores"));
        }
        if (isBlank(name)) {
            issues.add(new FieldIssue("name", "SUBJECT_DOMAIN_NAME_REQUIRED", "Name is required"));
        }
        if (martId == null) {
            issues.add(new FieldIssue("martId", "SUBJECT_DOMAIN_MART_REQUIRED", "A data mart is required"));
        }
        if (!NodeType.isValid(nodeType)) {
            issues.add(
                new FieldIssue(
                    "nodeType",
                    "SUBJECT_DOMAIN_NODE_TYPE_INVALID",
                    "Node type must be SUBJECT_DOMAIN, BUSINESS_OBJECT, or ANALYSIS_SUBJECT"
                )
            );
        }
        return issues;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
