package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.SQLException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

class ModelDeletionServiceTest {
    @Test void translatesOnlyKnownRefusalsAndPreservesTheirCause() {
        var jdbc=mock(JdbcTemplate.class);var id=UUID.randomUUID();
        var cause=new DataIntegrityViolationException("delete",new SQLException("MODEL_SPEC_DELETE_RUNNING"));
        when(jdbc.queryForObject(anyString(),eq(String.class),eq("default"),eq(id))).thenThrow(cause);
        var service=new ModelDeletionService(jdbc,new ObjectMapper());
        assertThatThrownBy(()->service.preview("default",id)).isInstanceOfSatisfying(ModelSpecException.class,error->{
            assertThat(error.code()).isEqualTo("MODEL_SPEC_DELETE_RUNNING");
            assertThat(error.getCause()).isSameAs(cause);
        });
        var other=new DataIntegrityViolationException("unrelated SQL failure");
        when(jdbc.queryForObject(anyString(),eq(String.class),eq("default"),eq(id))).thenThrow(other);
        assertThatThrownBy(()->service.preview("default",id)).isSameAs(other);
    }
}
