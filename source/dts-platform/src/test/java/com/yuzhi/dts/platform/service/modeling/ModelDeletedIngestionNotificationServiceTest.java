package com.yuzhi.dts.platform.service.modeling;

import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.yuzhi.dts.platform.service.ingestion.IngestionServiceClient;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.client.ResourceAccessException;

class ModelDeletedIngestionNotificationServiceTest {
    @Test void deliveryFailureKeepsTheCommittedNoticeAndAnAcknowledgementCompletesIt() {
        var jdbc=mock(JdbcTemplate.class);var ingestion=mock(IngestionServiceClient.class);UUID id=UUID.randomUUID();
        when(jdbc.query(anyString(),org.mockito.ArgumentMatchers.<RowMapper<UUID>>any())).thenReturn(List.of(id));
        doThrow(new ResourceAccessException("offline")).doNothing().when(ingestion).notifyModelDeleted(id);
        var worker=new ModelDeletedIngestionNotificationService(jdbc,ingestion);
        worker.notifyDeletedModels();
        verify(jdbc).update(contains("attempts=case"),eq(true),eq("offline"),eq(id));
        verify(jdbc,never()).update("delete from modeling_deleted_model_notice where model_spec_id=?",id);
        worker.notifyDeletedModels();
        verify(jdbc).update("delete from modeling_deleted_model_notice where model_spec_id=?",id);
    }
}
