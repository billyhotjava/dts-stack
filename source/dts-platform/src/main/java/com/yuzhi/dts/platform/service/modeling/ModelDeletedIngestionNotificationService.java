package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.ingestion.IngestionServiceClient;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.HttpServerErrorException;

/** Only committed model deletions become visible here. The ingestion owner performs its own cleanup. */
@Service
public class ModelDeletedIngestionNotificationService {
    private static final Logger LOG=LoggerFactory.getLogger(ModelDeletedIngestionNotificationService.class);
    private final JdbcTemplate jdbc;
    private final IngestionServiceClient ingestion;
    public ModelDeletedIngestionNotificationService(JdbcTemplate jdbc,IngestionServiceClient ingestion) {
        this.jdbc=jdbc;
        this.ingestion=ingestion;
    }
    // Platform connections run with auto-commit off; without a transaction the ledger delete/retry update is discarded.
    @Scheduled(fixedDelayString="${dts.modeling.deleted-model-notification-delay-ms:10000}")
    @Transactional
    public void notifyDeletedModels() {
        var pending=jdbc.query("select model_spec_id from modeling_deleted_model_notice where attempts<10 and next_attempt_at<=current_timestamp order by created_at,model_spec_id limit 10",
            (row,n)->row.getObject(1,UUID.class));
        for (UUID id : pending) {
            try {
                ingestion.notifyModelDeleted(id);
            } catch (RuntimeException failure) {
                boolean retry=failure instanceof ResourceAccessException || failure instanceof HttpServerErrorException;
                String error=failure.getMessage()==null ? failure.getClass().getSimpleName() : failure.getMessage();
                jdbc.update("update modeling_deleted_model_notice set attempts=case when ? then attempts+1 else 10 end,last_error=?,next_attempt_at=current_timestamp+interval '30 seconds' where model_spec_id=?",
                    retry,error.substring(0,Math.min(error.length(),2000)),id);
                LOG.error("Model deletion notification retained: modelSpecId={}",id,failure);
                continue;
            }
            jdbc.update("delete from modeling_deleted_model_notice where model_spec_id=?",id);
        }
    }
}
