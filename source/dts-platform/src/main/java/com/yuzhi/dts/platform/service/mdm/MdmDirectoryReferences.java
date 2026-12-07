package com.yuzhi.dts.platform.service.mdm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.platform.config.PlatformOutboundAdminProperties;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayEnvelope;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayException;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayRequestOptions;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayTarget;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayTransport;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponseException;
import tech.jhipster.web.rest.errors.ProblemDetailWithCause.ProblemDetailWithCauseBuilder;

/** Resolves stable directory references against dts-admin before accepting a record draft. */
@Component
public class MdmDirectoryReferences {

    private static final ParameterizedTypeReference<AdminGatewayEnvelope<ResolvedReferences>> REFERENCE_RESPONSE =
        new ParameterizedTypeReference<>() {};

    private final AdminGatewayTransport admin;
    private final PlatformOutboundAdminProperties properties;

    public MdmDirectoryReferences(AdminGatewayTransport admin, PlatformOutboundAdminProperties properties) {
        this.admin = admin;
        this.properties = properties;
    }

    public void validate(ObjectNode values, JsonNode catalog) {
        JsonNode fields = publishedFields(catalog);
        Set<String> knownFields = new HashSet<>();
        Set<String> departmentCodes = new LinkedHashSet<>();
        Set<String> personCodes = new LinkedHashSet<>();
        List<Reference> references = new ArrayList<>();
        for (JsonNode field : fields) {
            String code = field.path("code").asText();
            knownFields.add(code);
            String type = field.path("reference").asText("");
            JsonNode value = values.get(code);
            if (type.isEmpty() || value == null || value.isNull()) continue;
            if (!value.isTextual()) throw invalidReference(code);
            String input = value.textValue().strip();
            if (input.isEmpty()) continue;
            if (input.length() > 64) throw invalidReference(code);
            boolean department = "ORGANIZATION".equals(type);
            (department ? departmentCodes : personCodes).add(input);
            references.add(new Reference(code, input.toLowerCase(Locale.ROOT), department));
        }
        var keys = values.fieldNames();
        while (keys.hasNext()) {
            // Also reject fields added by a concurrent definition publish after this reference check started.
            if (!knownFields.contains(keys.next())) {
                throw problem(HttpStatus.BAD_REQUEST, "MDM_RECORD_INVALID_VALUES", "记录中包含当前对象定义以外的字段", null);
            }
        }
        if (references.isEmpty()) return;
        ResolvedReferences resolved = resolve(new ReferenceRequest(List.copyOf(departmentCodes), List.copyOf(personCodes)));
        for (Reference reference : references) {
            Map<String, String> codes = reference.department() ? resolved.departmentCodes() : resolved.personCodes();
            String canonical = codes.get(reference.key());
            if (canonical == null) throw invalidReference(reference.field());
            values.put(reference.field(), canonical);
        }
    }

    private ResolvedReferences resolve(ReferenceRequest request) {
        if (!properties.isEnabled()) throw directoryUnavailable(null);
        ResolvedReferences resolved;
        try {
            resolved = admin.exchangeEnvelopeData(AdminGatewayTarget.API, HttpMethod.POST,
                "/platform/directory/master-data/reference-check", request, REFERENCE_RESPONSE, AdminGatewayRequestOptions.defaults());
        } catch (AdminGatewayException ex) {
            throw directoryUnavailable(ex);
        }
        if (resolved == null || resolved.departmentCodes() == null || resolved.personCodes() == null) throw directoryUnavailable(null);
        return resolved;
    }

    private static JsonNode publishedFields(JsonNode catalog) {
        int currentVersion = catalog.path("currentVersion").asInt();
        if (currentVersion > 0) {
            for (JsonNode version : catalog.path("versions")) {
                JsonNode fields = version.path("definition").path("fields");
                if (version.path("version").asInt() == currentVersion && fields.isArray()) return fields;
            }
        }
        throw problem(HttpStatus.CONFLICT, "MDM_RECORD_DEFINITION_REQUIRED", "业务对象需要已发布的定义后才能维护记录", null);
    }

    private static ErrorResponseException invalidReference(String field) {
        var error = problem(HttpStatus.UNPROCESSABLE_ENTITY, "MDM_RECORD_REFERENCE_INVALID",
            "字段「" + field + "」必须引用有效的部门编码或人员编码", null);
        error.getBody().setProperty("field", field);
        return error;
    }

    private static ErrorResponseException directoryUnavailable(Throwable cause) {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "MDM_DIRECTORY_UNAVAILABLE", "部门和人员目录暂不可用，请稍后重试", cause);
    }

    private static ErrorResponseException problem(HttpStatus status, String code, String detail, Throwable cause) {
        return new ErrorResponseException(status,
            ProblemDetailWithCauseBuilder.instance().withStatus(status.value()).withDetail(detail).withProperty("code", code).build(), cause);
    }

    private record Reference(String field, String key, boolean department) {}
    private record ReferenceRequest(List<String> departmentCodes, List<String> personCodes) {}
    private record ResolvedReferences(Map<String, String> departmentCodes, Map<String, String> personCodes) {}
}
