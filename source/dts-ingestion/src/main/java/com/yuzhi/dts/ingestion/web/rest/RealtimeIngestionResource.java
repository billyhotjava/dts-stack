package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.service.etl.realtime.RealtimeIngestionRunner;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST endpoints for managing lightweight realtime micro-batch tasks
 * ({@code KAFKA_STREAM} and {@code DB_MICRO_BATCH}).
 */
@RestController
@RequestMapping("/api/ingestion/realtime")
public class RealtimeIngestionResource {

    private static final String INFRA_MAINTAINER_EXPRESSION =
        "hasAnyAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).INFRA_MAINTAINERS)";

    private final RealtimeIngestionRunner realtimeIngestionRunner;

    public RealtimeIngestionResource(RealtimeIngestionRunner realtimeIngestionRunner) {
        this.realtimeIngestionRunner = realtimeIngestionRunner;
    }

    @GetMapping("/tasks")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<List<RealtimeIngestionRunner.RealtimeTaskStateDTO>> listTasks() {
        return ResponseEntity.ok(realtimeIngestionRunner.listTasks());
    }

    @PostMapping("/tasks/{taskId}/start")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<RealtimeIngestionRunner.RealtimeTaskStateDTO> startTask(
        @PathVariable Long taskId,
        @RequestBody(required = false) RealtimeIngestionRunner.RealtimeStartRequest request
    ) {
        return ResponseEntity.ok(realtimeIngestionRunner.startTask(taskId, request));
    }

    @PostMapping("/tasks/{taskId}/stop")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<RealtimeIngestionRunner.RealtimeTaskStateDTO> stopTask(@PathVariable Long taskId) {
        return ResponseEntity.ok(realtimeIngestionRunner.stopTask(taskId));
    }

    @GetMapping("/tasks/{taskId}/status")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<RealtimeIngestionRunner.RealtimeTaskStateDTO> getTaskStatus(@PathVariable Long taskId) {
        return ResponseEntity.ok(realtimeIngestionRunner.getTaskStatus(taskId));
    }

    @PostMapping("/tasks/{taskId}/trigger-once")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<RealtimeIngestionRunner.RealtimeTaskStateDTO> triggerOnce(@PathVariable Long taskId) {
        return ResponseEntity.ok(realtimeIngestionRunner.triggerOnce(taskId));
    }
}
