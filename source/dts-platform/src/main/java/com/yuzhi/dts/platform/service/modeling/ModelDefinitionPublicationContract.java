package com.yuzhi.dts.platform.service.modeling;

import java.time.Instant;
import java.util.UUID;

/** Definition facts reference the existing canonical snapshot and never imply a data release. */
public final class ModelDefinitionPublicationContract {
    private ModelDefinitionPublicationContract() {}

    public enum Action { PUBLISH, WITHDRAW }
    public enum State { UNPUBLISHED, PUBLISHED, WITHDRAWN }
    public record ModelRef(UUID modelSpecId, int revision, String checksum) {}
    public record PublishCommand(int revision, String checksum, UUID expectedEventId, String idempotencyKey, String comment) {}
    public record WithdrawCommand(UUID expectedEventId, String idempotencyKey, String comment) {}
    public record Event(long order, UUID id, String tenantId, UUID modelSpecId, int revision, String checksum,
        Action action, UUID publicationId, UUID headAfterId, String idempotencyKey, String requestHash,
        String actorId, String comment, Instant createdAt) {
        public ModelRef modelRef() { return new ModelRef(modelSpecId, revision, checksum); }
    }
    public record Publication(UUID id, ModelRef model, String actorId, String comment, Instant publishedAt) {}
    public record Fact(int schemaVersion, String owner, UUID modelSpecId, State state, ModelRef savedDefinition,
        UUID lastEventId, Publication currentPublication, boolean canPublish, boolean canWithdraw, Instant observedAt) {}
    public record PublicationVersion(Publication publication, boolean withdrawn, Instant withdrawnAt, boolean canWithdraw) {}
    public record PublicationPage(UUID modelSpecId, java.util.List<PublicationVersion> content,
        UUID nextBeforePublicationId, Instant observedAt) {}
    public record CommandReceipt(UUID id, Action action, UUID publicationId, ModelRef definition,
        UUID headAfterId, String actorId, String comment, Instant createdAt) {}
    public record CommandResult(CommandReceipt command, Fact currentFact, boolean replayed) {}
}
