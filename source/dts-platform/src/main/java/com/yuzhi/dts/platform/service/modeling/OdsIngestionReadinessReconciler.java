package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.OdsIngestionEvidenceRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * One bounded proof request per tick, round-robin over waiting targets. Failure leaves readiness
 * unconfirmed.
 */
@Service
public class OdsIngestionReadinessReconciler {
    private static final Logger LOG =
            LoggerFactory.getLogger(OdsIngestionReadinessReconciler.class);
    private final OdsIngestionEvidenceRepository receipts;
    private final OdsIngestionEvidenceClient ingestion;
    private final ModelIngestionTargetService targets;
    private final ObjectMapper json;
    private UUID cursor;

    public OdsIngestionReadinessReconciler(
            OdsIngestionEvidenceRepository receipts,
            OdsIngestionEvidenceClient ingestion,
            ModelIngestionTargetService targets,
            ObjectMapper json) {
        this.receipts = receipts;
        this.ingestion = ingestion;
        this.targets = targets;
        this.json = json;
    }

    @Scheduled(
            fixedDelayString = "${dts.modeling.ods-readiness-delay-ms:10000}",
            initialDelayString = "${dts.modeling.ods-readiness-initial-delay-ms:30000}")
    public synchronized void reconcile() {
        var next = receipts.next(cursor);
        if (next.isEmpty()) {
            cursor = null;
            return;
        }
        var pending = next.getFirst();
        cursor = pending.id();
        try {
            var proof = ingestion.latest(pending.model(), pending.version(), pending.oid());
            if (proof == null
                    || !proof.found()
                    || proof.target() == null
                    || proof.rowsWritten() == null
                    || proof.rowsWritten() < 0
                    || proof.executionId() == null
                    || proof.revisionId() == null
                    || proof.completedAt() == null
                    || proof.effectiveChecksum() == null
                    || !proof.effectiveChecksum().matches("[a-f0-9]{64}")) return;
            var target = proof.target();
            if (!pending.model().equals(target.modelSpecId())
                    || !pending.version().equals(target.physicalVersion())
                    || !pending.oid().equals(target.objectId())) return;
            targets.validateForExecution(
                    pending.tenant(),
                    target); // Current model/build pins, registry generation and real OID are
                             // rechecked.
            String checksum = ModelWorkbookIO.sha256(json.writeValueAsBytes(proof));
            if (receipts.record(pending, proof, checksum))
                LOG.info(
                        "event=ods_data_ready model={} execution={} revision={} physicalVersion={}"
                            + " rowsWritten={} checksum={}",
                        pending.model(),
                        proof.executionId(),
                        proof.revisionId(),
                        pending.version(),
                        proof.rowsWritten(),
                        checksum);
        } catch (Exception failure) {
            LOG.warn(
                    "event=ods_readiness_deferred model={} physicalVersion={} reason={}",
                    pending.model(),
                    pending.version(),
                    failure instanceof ModelReleaseCandidateException typed
                            ? typed.code()
                            : "ODS_READINESS_PROOF_UNAVAILABLE");
        }
    }
}
