package com.yuzhi.dts.platform.repository.modeling;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;

/**
 * Bounded preparation keeps the existing outbox claim alive; a newer claim fences the old worker.
 */
@Repository
public class OdsDispatchClaimRenewal {
    private final JdbcTemplate jdbc;

    public OdsDispatchClaimRenewal(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @org.springframework.transaction.annotation.Transactional
    public void requireOwned(ModelMaterializationDispatchRepository.DispatchRecord dispatch) {
        Instant now = Instant.now();
        int changed =
                jdbc.update(
                        """
update modeling_materialization_dispatch set claimed_at=?,last_modified_at=?
  where id=? and tenant_id=? and candidate_id=? and candidate_version=? and status='CLAIMED' and dispatch_attempts=?
""",
                        Timestamp.from(now),
                        Timestamp.from(now),
                        dispatch.id(),
                        dispatch.tenantId(),
                        dispatch.candidateId(),
                        dispatch.candidateVersion(),
                        dispatch.dispatchAttempts());
        if (changed != 1)
            throw new com.yuzhi.dts.platform.service.modeling.OdsPreparationFailure(
                    "ODS_DISPATCH_CLAIM_LOST", false);
    }

    /** Caller must hold its status-update transaction; the row lock fences a concurrent reclaim. */
    @org.springframework.transaction.annotation.Transactional(
        propagation = org.springframework.transaction.annotation.Propagation.MANDATORY
    )
    public void requireOwnedLocked(ModelMaterializationDispatchRepository.DispatchRecord dispatch) {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager
                .isActualTransactionActive())
            throw new IllegalStateException("ODS_DISPATCH_TRANSACTION_REQUIRED");
        var matches =
                jdbc.queryForList(
                        """
select id from modeling_materialization_dispatch where id=? and tenant_id=? and candidate_id=?
 and candidate_version=? and status='CLAIMED' and dispatch_attempts=? for update
""",
                        java.util.UUID.class,
                        dispatch.id(),
                        dispatch.tenantId(),
                        dispatch.candidateId(),
                        dispatch.candidateVersion(),
                        dispatch.dispatchAttempts());
        if (matches.size() != 1)
            throw new com.yuzhi.dts.platform.service.modeling.OdsPreparationFailure(
                    "ODS_DISPATCH_CLAIM_LOST", false);
    }
}
