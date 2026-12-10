package com.yuzhi.dts.mdm.service;

import static com.yuzhi.dts.mdm.security.ServiceTokenAuthFilter.SNAPSHOT_FORBIDDEN_CODE;
import static com.yuzhi.dts.mdm.security.ServiceTokenAuthFilter.SNAPSHOT_FORBIDDEN_MESSAGE;

import com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel;
import com.yuzhi.dts.mdm.config.MdmSnapshotProperties.Grant;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Field;
import com.yuzhi.dts.mdm.repository.MdmObjectDefinitionRepository;
import com.yuzhi.dts.mdm.repository.MdmSnapshotRepository;
import com.yuzhi.dts.mdm.repository.MdmSnapshotRepository.SnapshotRecord;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MdmSnapshotService {

    private static final Logger log = LoggerFactory.getLogger(MdmSnapshotService.class);

    private final MdmObjectDefinitionRepository definitions;
    private final MdmSnapshotRepository records;

    public MdmSnapshotService(MdmObjectDefinitionRepository definitions, MdmSnapshotRepository records) {
        this.definitions = definitions;
        this.records = records;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 10)
    public Snapshot read(Grant grant, String objectCode) {
        if (!grant.objectCode().equals(objectCode) || MdmObjectDefinitionService.isDirectoryCode(objectCode)
            || definitions.identity(grant.domainId(), objectCode).isEmpty()) {
            throw forbidden();
        }
        var definition = definitions.published(objectCode).orElseThrow(MdmSnapshotService::forbidden).definition();
        var fieldCodes = definition.fields().stream().map(Field::code).collect(Collectors.toSet());
        if (!fieldCodes.containsAll(grant.fields())) {
            throw forbidden();
        }

        int maxLevel = DataSecurityLevel.parse(grant.maxDataLevel()).number();
        List<SnapshotRecord> rows = records.findSnapshot(grant.domainId(), objectCode, grant.departmentCodes(), maxLevel, grant.fields());
        log.info("mdm.business.snapshot.read subscription={} domain={} object={} count={}",
            grant.subscriptionId(), grant.domainId(), objectCode, rows.size());
        return new Snapshot(grant.domainId(), objectCode, rows);
    }

    private static MdmApiException forbidden() {
        return new MdmApiException(403, SNAPSHOT_FORBIDDEN_CODE, SNAPSHOT_FORBIDDEN_MESSAGE);
    }

    public record Snapshot(UUID domainId, String objectCode, List<SnapshotRecord> records) {}
}
