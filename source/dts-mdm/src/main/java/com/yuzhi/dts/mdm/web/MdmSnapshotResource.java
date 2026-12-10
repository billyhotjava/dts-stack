package com.yuzhi.dts.mdm.web;

import static com.yuzhi.dts.mdm.security.ServiceTokenAuthFilter.SNAPSHOT_OBJECTS_PATH;
import static com.yuzhi.dts.mdm.security.ServiceTokenAuthFilter.SNAPSHOT_SUBSCRIPTION_ATTR;

import com.yuzhi.dts.mdm.config.MdmSnapshotProperties.Grant;
import com.yuzhi.dts.mdm.service.MdmApiException;
import com.yuzhi.dts.mdm.service.MdmSnapshotService;
import com.yuzhi.dts.mdm.service.MdmSnapshotService.Snapshot;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MdmSnapshotResource {

    private final MdmSnapshotService snapshots;

    public MdmSnapshotResource(MdmSnapshotService snapshots) {
        this.snapshots = snapshots;
    }

    @GetMapping(SNAPSHOT_OBJECTS_PATH + "/{objectCode}/snapshot")
    public ApiEnvelope<Snapshot> snapshot(
        @PathVariable String objectCode,
        @RequestAttribute(SNAPSHOT_SUBSCRIPTION_ATTR) Grant grant,
        HttpServletRequest request
    ) {
        if (!request.getParameterMap().isEmpty()) {
            throw MdmApiException.badRequest("MDM_SNAPSHOT_INVALID_REQUEST", "完整快照接口不接受查询参数");
        }
        return ApiEnvelope.ok(snapshots.read(grant, objectCode));
    }
}
