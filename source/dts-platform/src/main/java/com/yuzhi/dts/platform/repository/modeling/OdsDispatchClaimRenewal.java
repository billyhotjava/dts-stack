package com.yuzhi.dts.platform.repository.modeling;

import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Bounded preparation keeps the existing outbox claim alive; a newer claim fences the old worker. */
@Repository
public class OdsDispatchClaimRenewal {
    private final JdbcTemplate jdbc;
    public OdsDispatchClaimRenewal(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    public void requireOwned(ModelMaterializationDispatchRepository.DispatchRecord dispatch) {
        Instant now=Instant.now();
        int changed=jdbc.update("""
            update modeling_materialization_dispatch set claimed_at=?,last_modified_at=?
              where id=? and tenant_id=? and candidate_id=? and candidate_version=? and status='CLAIMED' and dispatch_attempts=?
            """,Timestamp.from(now),Timestamp.from(now),dispatch.id(),dispatch.tenantId(),dispatch.candidateId(),dispatch.candidateVersion(),dispatch.dispatchAttempts());
        if(changed!=1) throw new IllegalStateException("ODS_DISPATCH_CLAIM_LOST");
    }
}
