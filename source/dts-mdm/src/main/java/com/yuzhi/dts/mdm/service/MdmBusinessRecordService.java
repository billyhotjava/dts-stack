package com.yuzhi.dts.mdm.service;

import static com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Operation.RESTORE;
import static com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Operation.RETIRE;
import static com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Operation.UPSERT;
import static com.yuzhi.dts.mdm.domain.MdmBusinessRecord.RecordStatus.ACTIVE;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.RuleType.UNIQUE_WHEN;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.APPROVED;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.DRAFT;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.IN_REVIEW;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.PUBLISHED;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.REJECTED;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.SUPERSEDED;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel;
import com.yuzhi.dts.mdm.domain.MdmApproval.Decision;
import com.yuzhi.dts.mdm.domain.MdmApproval.Provider;
import com.yuzhi.dts.mdm.domain.MdmApproval.Subject;
import com.yuzhi.dts.mdm.domain.MdmApproval.Ticket;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Actor;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Operation;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.RecordDetail;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.RecordPage;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Version;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.CodeRule;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Definition;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status;
import com.yuzhi.dts.mdm.repository.MdmBusinessRecordRepository;
import com.yuzhi.dts.mdm.repository.MdmBusinessRecordRepository.Identity;
import com.yuzhi.dts.mdm.repository.MdmBusinessRecordRepository.NewVersion;
import com.yuzhi.dts.mdm.repository.MdmBusinessRecordRepository.Scope;
import com.yuzhi.dts.mdm.repository.MdmBusinessRecordRepository.StoredVersion;
import com.yuzhi.dts.mdm.repository.MdmObjectDefinitionRepository;
import com.yuzhi.dts.mdm.service.BusinessRecordValues.Validated;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MdmBusinessRecordService {

    private static final Pattern OBJECT_CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");
    /** The external approval system is the authority for tickets routed to it; DTS does not hold its approvers' clearance. */
    private static final String EXTERNAL_CLEARANCE = Arrays.stream(DataSecurityLevel.values())
        .max(Comparator.comparingInt(DataSecurityLevel::number)).orElseThrow().code();

    private final MdmBusinessRecordRepository records;
    private final MdmObjectDefinitionRepository definitions;
    private final MdmApprovalTickets tickets;

    public MdmBusinessRecordService(
        MdmBusinessRecordRepository records, MdmObjectDefinitionRepository definitions, MdmApprovalTickets tickets
    ) {
        this.records = records;
        this.definitions = definitions;
        this.tickets = tickets;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public RecordPage list(UUID domainId, String objectCode, Actor actor, int page, int size, String keyword) {
        Scope scope = scope(actor);
        publishedDefinition(domainId, objectCode, false);
        if (page < 0 || page > 100_000 || size < 1 || size > 100) {
            throw BusinessRecordValues.invalid("分页参数超出范围");
        }
        String term = keyword == null ? "" : keyword.strip().toUpperCase(Locale.ROOT);
        if (term.length() > 128 || term.indexOf(0) >= 0) throw BusinessRecordValues.invalid("查询内容超出范围");
        return new RecordPage(records.list(objectCode, scope, page * size, size, term), records.count(objectCode, scope, term), page, size);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public RecordDetail detail(UUID domainId, String objectCode, UUID recordId, Actor actor) {
        Scope scope = scope(actor);
        publishedDefinition(domainId, objectCode, false);
        Identity identity = identity(objectCode, recordId, scope, false);
        List<Version> versions = records.visibleVersions(recordId, scope);
        if (versions.isEmpty()) throw notFound();
        if (!actor.edit() && !actor.review() && !actor.publish()) {
            versions = versions.stream().map(Version::withoutWorkflowParticipants).toList();
        }
        return new RecordDetail(recordId, identity.businessKey(), identity.ownerDepartmentCode(), identity.currentVersion(),
            identity.status(), versions, actor.id());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Version create(UUID domainId, String objectCode, JsonNode values, String classification, UUID requestId, Actor actor) {
        Scope scope = scope(actor);
        requirePermission(actor.edit());
        requireRequestId(requestId);
        var model = publishedDefinition(domainId, objectCode, true);
        Definition definition = model.definition();
        CodeRule codeRule = definition.codeRule();
        String fingerprint = fingerprint(null, null, UPSERT, null, null, values, classification);
        if (codeRule != null) records.lockAutomaticCreateRequest(objectCode, requestId);
        Optional<Version> previous = replay(objectCode, requestId, fingerprint, scope);
        if (previous.isPresent()) return previous.orElseThrow();
        DataSecurityLevel level = validationLevel(definition, classification, scope);
        if (codeRule != null) {
            values = withGeneratedBusinessKey(objectCode, definition, codeRule, values, scope);
        }
        Validated input = BusinessRecordValues.validate(definition, values, level);
        String department = proposedDepartment(model, input);
        if (codeRule == null) requireCreateDepartment(department, scope);
        UUID recordId = UUID.randomUUID();
        if (!records.insertRecord(recordId, objectCode, input.businessKey(), department)) {
            return replay(objectCode, requestId, fingerprint, scope).orElseThrow(() ->
                MdmApiException.conflict("MDM_RECORD_DUPLICATE_KEY", "该业务编码已登记，请检查后使用现有记录")
            );
        }

        requireUniqueValues(model, objectCode, recordId, input);
        return insert(model, objectCode, recordId, null, requestId, fingerprint, UPSERT, null, input, actor, null);
    }

    @Transactional
    public Version revise(
        UUID domainId, String objectCode, UUID recordId, Integer baseVersion,
        JsonNode values, String classification, UUID requestId, Actor actor
    ) {
        Scope scope = scope(actor);
        requirePermission(actor.edit());
        requireRequestId(requestId);
        var model = publishedDefinition(domainId, objectCode, true);
        Identity identity = identity(objectCode, recordId, scope, true);
        String fingerprint = fingerprint(recordId, baseVersion, UPSERT, null, null, values, classification);
        Optional<Version> previous = replay(objectCode, requestId, fingerprint, scope);
        if (previous.isPresent()) return previous.orElseThrow();
        requireBaseAndNoOpen(identity, baseVersion);
        if (identity.status() == MdmBusinessRecord.RecordStatus.RETIRED) {
            throw stateConflict("该记录已退役，请先发起恢复");
        }
        Integer minimum = identity.currentClassification();
        Version source;
        if (baseVersion == null) {
            source = records.latestVersion(recordId).orElseThrow(MdmBusinessRecordService::notFound).version();
            requireState(source, REJECTED);
            requireAuthor(source, actor);
            requireVisibleVersion(source, scope);
            minimum = dataLevel(source.classification()).number();
        } else {
            source = storedVersion(recordId, baseVersion, scope).version();
        }
        Validated input = validate(model, withLegacyOwner(identity, model, source, values), classification, scope);
        requireUnchangedIdentity(identity, model, input);
        preventDowngrade(input.level(), minimum);
        requireUniqueValues(model, objectCode, recordId, input);
        return insert(model, objectCode, recordId, baseVersion, requestId, fingerprint, UPSERT, null, input, actor, null);
    }

    @Transactional
    public Version update(
        UUID domainId, String objectCode, UUID recordId, int version, long revision,
        JsonNode values, String classification, Actor actor
    ) {
        Scope scope = scope(actor);
        requirePermission(actor.edit());
        var model = publishedDefinition(domainId, objectCode, true);
        Identity identity = identity(objectCode, recordId, scope, true);
        StoredVersion stored = storedVersion(recordId, version, scope);
        Version current = stored.version();
        requireState(current, DRAFT);
        requireAuthor(current, actor);
        if (current.operation() != UPSERT) throw stateConflict("请通过记录的维护入口编辑字段");
        Validated input = validate(model, withLegacyOwner(identity, model, current, values), classification, scope);
        requireUnchangedIdentity(identity, model, input);
        preventDowngrade(input.level(), dataLevel(current.classification()).number());
        if (isImmediateReplay(current, revision, DRAFT) && current.definitionVersion() == model.version()
            && current.values().equals(input.values()) && dataLevel(current.classification()).number() == input.level()) {
            return current;
        }
        requireRevision(current, revision);
        requireUniqueValues(model, objectCode, recordId, input);
        return records.updateDraft(current, input.values(), input.level(), model.version());
    }

    @Transactional
    public Version submit(
        UUID domainId, String objectCode, UUID recordId, int version, long revision, String comment, Actor actor
    ) {
        Scope scope = scope(actor);
        requirePermission(actor.edit());
        var model = publishedDefinition(domainId, objectCode, true);
        Identity identity = identity(objectCode, recordId, scope, true);
        StoredVersion stored = storedVersion(recordId, version, scope);
        Version current = stored.version();
        requireAuthor(current, actor);
        String note = BusinessRecordValues.comment(comment, false);
        if (isImmediateReplay(current, revision, IN_REVIEW) && Objects.equals(note, stored.submitComment())) return current;
        if (current.status() == APPROVED && current.revision() == revision + 2 &&
            MdmApprovalTickets.SYSTEM.equals(current.reviewerId()) && Objects.equals(note, stored.submitComment())) {
            return current;
        }

        requireRevision(current, revision);
        requireState(current, DRAFT);
        requireCurrentBase(identity, current.baseVersion());
        JsonNode values = withLegacyOwner(identity, model, current, current.values());
        Validated input = validate(model, values, current.classification(), scope);
        requireUnchangedIdentity(identity, model, input);
        if (current.operation() != RETIRE) requireUniqueValues(model, objectCode, recordId, input);
        Version submitted = records.submit(current, values, model.version(), note);
        if (tickets.open(Subject.record(domainId, objectCode, recordId, submitted.version()), submitted.revision(), actor.id())) {
            return records.review(submitted, APPROVED, MdmApprovalTickets.SYSTEM, MdmApprovalTickets.AUTO_REASON);
        }
        return submitted;
    }

    @Transactional
    public Version approve(
        UUID domainId, String objectCode, UUID recordId, int version, long revision, String comment, Actor actor
    ) {
        return review(domainId, objectCode, recordId, version, revision, comment, actor, APPROVED, Provider.BUILTIN, null);
    }

    @Transactional
    public Version reject(
        UUID domainId, String objectCode, UUID recordId, int version, long revision, String comment, Actor actor
    ) {
        return review(domainId, objectCode, recordId, version, revision, comment, actor, REJECTED, Provider.BUILTIN, null);
    }

    /** Applies a decision delivered by the external approval system to the version its ticket was opened for. */
    @Transactional(propagation = Propagation.MANDATORY)
    Version decideExternally(Ticket ticket, Decision decision, String approverId, String comment, String externalRef) {
        var approver = new Actor(approverId, false, true, false, EXTERNAL_CLEARANCE, null, true);
        return review(
            ticket.domainId(), ticket.objectCode(), ticket.recordId(), ticket.version(), ticket.submittedRevision(), comment, approver,
            decision == Decision.APPROVE ? APPROVED : REJECTED, Provider.EXTERNAL, externalRef
        );
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Version publish(
        UUID domainId, String objectCode, UUID recordId, int version, long revision, String comment, Actor actor
    ) {
        Scope scope = scope(actor);
        requirePermission(actor.publish());
        var model = publishedDefinition(domainId, objectCode, true);
        Identity identity = identity(objectCode, recordId, scope, true);
        StoredVersion stored = storedVersion(recordId, version, scope);
        Version current = stored.version();
        String note = BusinessRecordValues.comment(comment, false);
        if ((isImmediateReplay(current, revision, PUBLISHED) || isImmediateReplay(current, revision, SUPERSEDED))
            && actor.id().equals(current.publisherId()) && Objects.equals(note, stored.publishComment())) {
            return current;
        }

        requireRevision(current, revision);
        requireState(current, APPROVED);
        requireCurrentBase(identity, current.baseVersion());
        preventDowngrade(dataLevel(current.classification()).number(), identity.currentClassification());
        JsonNode values = withLegacyOwner(identity, model, current, current.values());
        Validated input = validate(model, values, current.classification(), scope);
        requireUnchangedIdentity(identity, model, input);
        if (model.definition().rules().stream().anyMatch(rule -> rule.type() == UNIQUE_WHEN)) {
            // Serialize publications for this object without upgrading the definition row's shared lock.
            // The subsequent statement sees the last committed current versions, including retirements.
            records.lockUniquePublication(objectCode);
            if (current.operation() != RETIRE) requireUniqueValues(model, objectCode, recordId, input);
        }
        return records.publish(current, values, model.version(), identity.currentVersion(), actor.id(), note);
    }

    @Transactional
    public Version retire(UUID domainId, String objectCode, UUID recordId, int baseVersion, String comment, UUID requestId, Actor actor) {
        return lifecycle(domainId, objectCode, recordId, baseVersion, null, comment, requestId, actor, RETIRE);
    }

    @Transactional
    public Version restore(
        UUID domainId, String objectCode, UUID recordId, int baseVersion, int targetVersion, String comment, UUID requestId, Actor actor
    ) {
        return lifecycle(domainId, objectCode, recordId, baseVersion, targetVersion, comment, requestId, actor, RESTORE);
    }

    private Version lifecycle(
        UUID domainId, String objectCode, UUID recordId, int baseVersion, Integer targetVersion,
        String comment, UUID requestId, Actor actor, Operation operation
    ) {
        Scope scope = scope(actor);
        requirePermission(actor.edit());
        requireRequestId(requestId);
        var model = publishedDefinition(domainId, objectCode, true);
        Identity identity = identity(objectCode, recordId, scope, true);
        String note = BusinessRecordValues.comment(comment, true);
        String fingerprint = fingerprint(recordId, baseVersion, operation, targetVersion, note, null, null);
        Optional<Version> previous = replay(objectCode, requestId, fingerprint, scope);
        if (previous.isPresent()) return previous.orElseThrow();

        requireBaseAndNoOpen(identity, baseVersion);
        if (operation == RETIRE && identity.status() != ACTIVE) throw stateConflict("只有生效记录可以申请退役");
        Version source = storedVersion(recordId, targetVersion == null ? baseVersion : targetVersion, scope).version();
        if (operation == RESTORE && (source.operation() == RETIRE || (source.status() != PUBLISHED && source.status() != SUPERSEDED))) {
            throw stateConflict("请选择可恢复的已发布版本");
        }
        int classification = Math.max(identity.currentClassification(), dataLevel(source.classification()).number());
        DataSecurityLevel level = DataSecurityLevel.fromNumber(classification);
        ObjectNode candidate = source.values().deepCopy();
        String classificationField = model.definition().classificationField();
        if (classificationField != null) candidate.put(classificationField, level.code());
        Validated input = validate(model, withLegacyOwner(identity, model, source, candidate), level.code(), scope);
        requireUnchangedIdentity(identity, model, input);
        if (operation == RESTORE) requireUniqueValues(model, objectCode, recordId, input);
        return insert(model, objectCode, recordId, baseVersion, requestId, fingerprint, operation, targetVersion, input, actor, note);
    }

    private Version review(
        UUID domainId, String objectCode, UUID recordId, int version, long revision, String comment, Actor actor, Status target,
        Provider channel, String externalRef
    ) {
        Scope scope = scope(actor);
        requirePermission(actor.review());
        publishedDefinition(domainId, objectCode, true);
        Identity identity = identity(objectCode, recordId, scope, true);
        Version current = storedVersion(recordId, version, scope).version();
        if (actor.id().equals(current.authorId())) {
            throw forbidden("MDM_RECORD_SELF_REVIEW", "请由其他有权人员审核记录");
        }
        String note = BusinessRecordValues.comment(comment, target == REJECTED);
        if (isImmediateReplay(current, revision, target) && actor.id().equals(current.reviewerId())
            && Objects.equals(note, current.reviewComment())) {
            return current;
        }

        requireRevision(current, revision);
        requireState(current, IN_REVIEW);
        requireCurrentBase(identity, current.baseVersion());
        Ticket ticket = tickets.requireChannel(Subject.record(domainId, objectCode, recordId, version), channel);
        Version reviewed = records.review(current, target, actor.id(), note);
        tickets.close(ticket, target == APPROVED ? Decision.APPROVE : Decision.REJECT, actor.id(), note, externalRef);
        return reviewed;
    }

    private MdmObjectDefinition.Version publishedDefinition(UUID domainId, String objectCode, boolean forWrite) {
        if (domainId == null || objectCode == null || !OBJECT_CODE.matcher(objectCode).matches()
            || MdmObjectDefinitionService.isDirectoryCode(objectCode) || !records.hasObject(domainId, objectCode, forWrite)) {
            throw notFound();
        }
        return definitions.published(objectCode).orElseThrow(() ->
            MdmApiException.conflict("MDM_RECORD_DEFINITION_REQUIRED", "请先发布该业务对象的定义")
        );
    }

    private Identity identity(String objectCode, UUID recordId, Scope scope, boolean forWrite) {
        return records.find(objectCode, recordId, scope, forWrite).orElseThrow(MdmBusinessRecordService::notFound);
    }

    private StoredVersion storedVersion(UUID id, int version, Scope scope) {
        StoredVersion stored = records.findVersion(id, version).orElseThrow(MdmBusinessRecordService::notFound);
        requireVisibleVersion(stored.version(), scope);
        return stored;
    }

    private Optional<Version> replay(String objectCode, UUID requestId, String fingerprint, Scope scope) {
        return records.findByRequest(objectCode, requestId).map(stored -> {
            Version version = stored.version();
            identity(objectCode, version.recordId(), scope, false);
            requireVisibleVersion(version, scope);
            if (!scope.actor().id().equals(version.authorId()) || !fingerprint.equals(stored.requestFingerprint())) {
                throw requestConflict();
            }
            return version;
        });
    }

    private Version insert(
        MdmObjectDefinition.Version model, String objectCode, UUID recordId, Integer baseVersion, UUID requestId, String fingerprint,
        Operation operation, Integer targetVersion, Validated input, Actor actor, String note
    ) {
        return records.insertDraft(new NewVersion(
            recordId, objectCode, model.version(), baseVersion, requestId, fingerprint, operation, targetVersion,
            input.values(), input.level(), actor.id(), note
        )).orElseThrow(MdmBusinessRecordService::requestConflict);
    }

    private Validated validate(
        MdmObjectDefinition.Version model, JsonNode values, String classification, Scope scope
    ) {
        Definition definition = model.definition();
        return BusinessRecordValues.validate(definition, values, validationLevel(definition, classification, scope));
    }

    private static DataSecurityLevel validationLevel(Definition definition, String classification, Scope scope) {
        DataSecurityLevel level = requireClearance(classification, scope);
        if (definition.ownerDepartmentField() == null) {
            throw MdmApiException.conflict("MDM_RECORD_DEFINITION_REQUIRED", "请在已发布对象定义中配置归口部门字段");
        }
        String configured = definition.minimumClassification();
        DataSecurityLevel minimum = configured == null ? DataSecurityLevel.INTERNAL : dataLevel(configured);
        if (level.number() < minimum.number()) {
            throw BusinessRecordValues.invalid("记录密级须至少为" + minimum.labelZh());
        }
        return level;
    }

    private ObjectNode withGeneratedBusinessKey(String objectCode, Definition definition, CodeRule codeRule, JsonNode values, Scope scope) {
        if (!(values instanceof ObjectNode submitted)) {
            throw BusinessRecordValues.invalid("请按已发布的对象定义填写字段");
        }
        String businessKey = definition.businessKey();
        if (submitted.has(businessKey)) {
            throw new MdmApiException(400, "MDM_RECORD_INVALID_VALUES", "自动生成编码的记录新增时须省略业务键", businessKey);
        }
        String owner = definition.ownerDepartmentField();
        JsonNode department = submitted.path(owner);
        if (!department.isTextual() || department.textValue().isBlank()) {
            throw new MdmApiException(400, "MDM_RECORD_INVALID_VALUES", "请填写归口部门", owner);
        }
        requireCreateDepartment(BusinessRecordValues.normalizeDepartment(department.textValue()), scope);

        int width = codeRule.serialWidth();
        long maxSerial = Long.parseLong("9".repeat(width));
        long serial = records.nextBusinessCodeSerial(objectCode, maxSerial).orElseThrow(() ->
            MdmApiException.conflict("MDM_RECORD_CODE_EXHAUSTED", "业务编码流水号已用尽")
        );
        String digits = Long.toString(serial);
        return submitted.deepCopy().put(businessKey, codeRule.prefix() + "0".repeat(width - digits.length()) + digits);
    }

    private static void requireCreateDepartment(String department, Scope scope) {
        if (department.isEmpty() || (!scope.actor().institutionWide() && !department.equals(scope.departmentCode()))) {
            throw forbidden("MDM_RECORD_PERMISSION_REQUIRED", "请使用有维护权限的责任部门");
        }
    }

    private JsonNode withLegacyOwner(Identity identity, MdmObjectDefinition.Version model, Version source, JsonNode values) {
        String field = model.definition().ownerDepartmentField();
        if (field == null || model.version() == source.definitionVersion() || !(values instanceof ObjectNode submitted)
            || submitted.has(field)) {
            return values;
        }
        var sourceDefinition = definitions.findVersion(identity.objectCode(), source.definitionVersion()).orElseThrow();
        if (sourceDefinition.version().definition().ownerDepartmentField() != null) {
            return values;
        }
        return submitted.deepCopy().put(field, identity.ownerDepartmentCode());
    }

    private void requireUniqueValues(MdmObjectDefinition.Version model, String objectCode, UUID recordId, Validated input) {
        for (var rule : model.definition().rules()) {
            if (rule.type() != UNIQUE_WHEN) continue;
            JsonNode value = input.values().get(rule.field());
            if (value != null && BusinessRecordValues.conditionMatches(rule.when(), input.values())
                && records.hasCurrentUniqueConflict(objectCode, recordId, rule, value)) {
                throw new MdmApiException(409, "MDM_RECORD_UNIQUE_CONFLICT", rule.message(), rule.field());
            }
        }
    }

    private void requireBaseAndNoOpen(Identity identity, Integer baseVersion) {
        requireCurrentBase(identity, baseVersion);
        if (records.hasOpenVersion(identity.id())) {
            throw stateConflict("此记录已有待处理变更，请先完成当前版本");
        }
    }

    private static void requireUnchangedIdentity(Identity identity, MdmObjectDefinition.Version model, Validated draft) {
        if (!identity.businessKey().equals(draft.businessKey())) {
            throw BusinessRecordValues.invalid("已登记的业务编码不可修改");
        }
        if (!identity.ownerDepartmentCode().equals(proposedDepartment(model, draft))) {
            throw BusinessRecordValues.invalid("记录所属责任部门不可通过编辑变更");
        }
    }

    private static String proposedDepartment(MdmObjectDefinition.Version model, Validated input) {
        return BusinessRecordValues.normalizeDepartment(input.values().path(model.definition().ownerDepartmentField()).asText());
    }

    private static Scope scope(Actor actor) {
        if (actor == null || actor.id() == null || actor.id().isBlank() || actor.id().length() > 255 || actor.id().indexOf(0) >= 0
            || actor.maxDataLevel() == null) {
            throw forbidden("MDM_RECORD_PERMISSION_REQUIRED", "缺少可信的主数据操作身份或访问级别");
        }
        DataSecurityLevel max = DataSecurityLevel.parse(actor.maxDataLevel());
        if (max == null || !max.code().equals(actor.maxDataLevel())) {
            throw forbidden("MDM_RECORD_PERMISSION_REQUIRED", "主数据访问级别无效");
        }
        return new Scope(actor, max.number(), BusinessRecordValues.normalizeDepartment(actor.departmentCode()));
    }

    private static DataSecurityLevel requireClearance(String classification, Scope scope) {
        DataSecurityLevel level = dataLevel(classification);
        if (level.number() > scope.maxLevel()) {
            throw forbidden("MDM_RECORD_CLASSIFICATION_DENIED", "记录密级超出当前账号授权范围");
        }
        return level;
    }

    private static void requireVisibleVersion(Version version, Scope scope) {
        if (dataLevel(version.classification()).number() > scope.maxLevel()) throw notFound();
    }

    private static DataSecurityLevel dataLevel(String classification) {
        DataSecurityLevel level = DataSecurityLevel.parse(classification);
        if (level == null || !level.code().equals(classification)) {
            throw BusinessRecordValues.invalid("请选择有效的记录密级");
        }
        return level;
    }

    private static void preventDowngrade(int level, Integer previousLevel) {
        if (previousLevel != null && level < previousLevel) {
            throw BusinessRecordValues.invalid("普通记录变更不可降低密级");
        }
    }

    private static void requireRequestId(UUID requestId) {
        if (requestId == null) throw BusinessRecordValues.invalid("缺少请求标识");
    }

    private static void requireRevision(Version version, long revision) {
        if (revision < 1 || version.revision() != revision) {
            throw MdmApiException.conflict("MDM_RECORD_VERSION_CONFLICT", "记录版本已变化，请刷新后重试");
        }
    }

    private static void requireCurrentBase(Identity identity, Integer baseVersion) {
        if (!Objects.equals(baseVersion, identity.currentVersion())) {
            throw MdmApiException.conflict("MDM_RECORD_VERSION_CONFLICT", "记录的生效版本已变化，请刷新后重试");
        }
    }

    private static boolean isImmediateReplay(Version version, long previousRevision, Status status) {
        return previousRevision > 0 && version.revision() - 1 == previousRevision && version.status() == status;
    }

    private static void requireState(Version version, Status expected) {
        if (version.status() != expected) throw stateConflict("当前记录状态无法执行该操作");
    }

    private static void requireAuthor(Version version, Actor actor) {
        if (!actor.id().equals(version.authorId())) {
            throw forbidden("MDM_RECORD_AUTHOR_REQUIRED", "只有草稿作者可以编辑和提交该版本");
        }
    }

    private static void requirePermission(boolean permitted) {
        if (!permitted) throw forbidden("MDM_RECORD_PERMISSION_REQUIRED", "当前账号没有该主数据操作权限");
    }

    private static MdmApiException stateConflict(String message) {
        return MdmApiException.conflict("MDM_RECORD_STATE_CONFLICT", message);
    }

    private static MdmApiException notFound() {
        return MdmApiException.notFound("MDM_RECORD_NOT_FOUND", "未找到可访问的业务主数据记录");
    }

    private static MdmApiException requestConflict() {
        return MdmApiException.conflict("MDM_RECORD_REQUEST_CONFLICT", "请求标识已使用，请从当前记录重新发起");
    }

    private static MdmApiException forbidden(String code, String message) {
        return new MdmApiException(403, code, message);
    }

    private static String fingerprint(
        UUID recordId, Integer baseVersion, Operation operation, Integer targetVersion, String note, JsonNode values, String classification
    ) {
        ObjectNode request = JsonNodeFactory.instance.objectNode()
            .put("recordId", recordId == null ? null : recordId.toString())
            .put("baseVersion", baseVersion)
            .put("operation", operation.name())
            .put("targetVersion", targetVersion)
            .put("note", note)
            .put("classification", classification);
        if (values != null) {
            ObjectNode ordered = request.putObject("values");
            values.properties().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> ordered.set(entry.getKey(), entry.getValue()));
        }
        try {
            byte[] bytes = request.toString().getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException cause) {
            throw new IllegalStateException("Unable to fingerprint master data request", cause);
        }
    }
}
