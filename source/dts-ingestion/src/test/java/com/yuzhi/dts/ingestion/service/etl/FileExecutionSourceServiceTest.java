package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.*;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.service.IngestionAccessContractService;
import java.util.*;
import org.junit.jupiter.api.Test;

class FileExecutionSourceServiceTest {
    private final ObjectMapper json=new ObjectMapper();
    private final IngestionExecutionRepository executions=mock(IngestionExecutionRepository.class);
    private final IngestionAccessContractService contracts=mock(IngestionAccessContractService.class);
    private final FileExecutionSourceService service=new FileExecutionSourceService(executions,contracts,json);
    private IngestionTask task() {
        var task=new IngestionTask(); task.setId(1L);
        task.setSourceConfig(json.createObjectNode().put("_fileId","f1").put("_fileHash","abc")
            .put("_fileType","excel").put("_containerPath","/opt/addax/jobs/uploads/f1.enc"));
        return task;
    }
    private Map<String,Object> job(String path) {
        return Map.of("job",Map.of("content",List.of(Map.of("reader",Map.of("name","excelreader","parameter",
            Map.of("path",List.of(path),"includeSourceRowNumber",true,"sourceRowNumberKind","WORKSHEET_ROW",
                "sourceRowNumberContractVersion",1,"sheetIndex",2))))));
    }
    @Test void proofComesFromTheActualReaderAndItsSelectedSheet() {
        var task=task(); var snapshot=service.capture(task,job("/opt/addax/jobs/uploads/f1.enc"));
        assertThat(snapshot.path("positionVerified").asBoolean()).isTrue();
        assertThat(snapshot.path("sheetIndex").asInt()).isEqualTo(2);
        assertThat(snapshot.path("fileHash").asText()).isEqualTo("abc");
        assertThat(service.capture(task,job("/other-file.enc")).path("positionVerified").asBoolean()).isFalse();
    }
    @Test void historyUsesItsSealedRevisionAndNeverTheCurrentDraft() {
        var current=task(); ((com.fasterxml.jackson.databind.node.ObjectNode)current.getSourceConfig()).put("_fileId","current");
        var run=new IngestionExecution(); run.setTask(current); run.setTaskRevisionId(7L);
        when(executions.findById(8L)).thenReturn(Optional.of(run));
        when(contracts.materializeExecutionTask(current,7L)).thenReturn(task());
        var source=service.get(1,8);
        assertThat(source.fileId()).isEqualTo("f1"); assertThat(source.positionVerified()).isFalse();
        assertThatThrownBy(()->service.get(2,8)).isInstanceOf(NoSuchElementException.class);
    }
    @Test void noRevisionAndNoSnapshotIsExplicitlyUnavailable() {
        var run=new IngestionExecution();run.setTask(task());when(executions.findById(8L)).thenReturn(Optional.of(run));
        assertThat(service.get(1,8).fileId()).isNull();verifyNoInteractions(contracts);
    }
}
