package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.AirflowProperties;
import com.yuzhi.dts.platform.service.etl.AirflowClient;
import com.yuzhi.dts.platform.service.etl.DbtDagService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class ModelDeletedDagCleanupServiceTest {
    @TempDir Path directory;
    @Test void removesOnlyTheManagedDagAndRetainsFailedMetadataCleanupForRetry() throws Exception {
        String id="dts_plan_"+"a".repeat(32);
        var properties=new AirflowProperties();properties.setDagsDir(directory.toString());
        var dags=new DbtDagService(properties,new ObjectMapper());
        Files.writeString(directory.resolve(id+".py"),"managed");
        Files.writeString(directory.resolve("other.py"),"unrelated");
        var jdbc=mock(JdbcTemplate.class);var airflow=mock(AirflowClient.class);
        when(jdbc.query(anyString(),org.mockito.ArgumentMatchers.<RowMapper<String>>any())).thenReturn(List.of(id));
        doThrow(new org.springframework.web.client.ResourceAccessException("temporary outage")).doNothing().when(airflow).deleteDagMetadata(id);
        var cleanup=new ModelDeletedDagCleanupService(jdbc,airflow,dags);
        cleanup.cleanup();
        assertThat(directory.resolve(id+".py")).doesNotExist();
        assertThat(directory.resolve("other.py")).exists();
        verify(jdbc,never()).update("delete from modeling_deleted_plan_dag where dag_id=?",id);
        verify(jdbc).update(contains("attempts=case"),eq(true),eq("temporary outage"),eq(id));
        cleanup.cleanup();
        verify(jdbc).update("delete from modeling_deleted_plan_dag where dag_id=?",id);
        assertThatThrownBy(() -> dags.deletePlanDag("../other")).isInstanceOf(IllegalArgumentException.class);
    }
}
