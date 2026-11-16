package com.yuzhi.dts.dataservice.mdm;

import com.yuzhi.dts.dataservice.web.OpenApiError;
import com.yuzhi.dts.dataservice.web.OpenApiException;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/** F4/T02: reads only the local snapshot; never calls dts-admin or dts-platform. */
@Service
public class OpenMdmQueryService {

    private static final Pattern ORG_CODE = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    private final MdmSnapshotRepository repository;

    public OpenMdmQueryService(MdmSnapshotRepository repository) {
        this.repository = repository;
    }

    public Result<MdmDept> depts(String rawStatus, String rawOrgCode) {
        String status = parseStatus(rawStatus);
        String orgCode = parseOrgCode(rawOrgCode);
        Instant asOf = requireSnapshot(MdmDataset.DEPTS);
        return new Result<>(repository.findDepts(status, orgCode), asOf);
    }

    public Result<MdmUserView> users(String rawStatus, String rawOrgCode) {
        String status = parseStatus(rawStatus);
        String orgCode = parseOrgCode(rawOrgCode);
        Instant asOf = requireSnapshot(MdmDataset.USERS);
        Integer statusNumber = status == null ? null : Integer.valueOf(status);
        List<MdmUserView> users = repository.findUsers(statusNumber, orgCode).stream().map(MdmUserView::of).toList();
        return new Result<>(users, asOf);
    }

    /** First deployment: the snapshot has never been filled, so answer 503 instead of an empty list. */
    private Instant requireSnapshot(MdmDataset dataset) {
        SnapshotState state = repository.findState(dataset).orElse(null);
        if (state == null || !state.everSynced()) {
            throw new OpenApiException(OpenApiError.SERVICE_UNAVAILABLE);
        }
        return state.asOf();
    }

    static String parseStatus(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        if ("0".equals(raw) || "1".equals(raw)) {
            return raw;
        }
        throw new OpenApiException(OpenApiError.PARAM_INVALID);
    }

    static String parseOrgCode(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        if (!ORG_CODE.matcher(raw).matches()) {
            throw new OpenApiException(OpenApiError.PARAM_INVALID);
        }
        return raw;
    }

    public record Result<T>(List<T> items, Instant asOf) {}
}
