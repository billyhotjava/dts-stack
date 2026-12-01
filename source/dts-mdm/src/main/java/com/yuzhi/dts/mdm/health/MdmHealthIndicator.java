package com.yuzhi.dts.mdm.health;

import com.yuzhi.dts.mdm.repository.MdmChangeLogRepository;
import com.yuzhi.dts.mdm.repository.MdmOrganizationRepository;
import com.yuzhi.dts.mdm.repository.MdmPersonRepository;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * Own-database-only health check (M-1). Never probes dts-admin, dts-platform, or Keycloak.
 */
@Component("mdm")
public class MdmHealthIndicator implements HealthIndicator {

    private final MdmOrganizationRepository organizationRepository;
    private final MdmPersonRepository personRepository;
    private final MdmChangeLogRepository changeLogRepository;

    public MdmHealthIndicator(
        MdmOrganizationRepository organizationRepository,
        MdmPersonRepository personRepository,
        MdmChangeLogRepository changeLogRepository
    ) {
        this.organizationRepository = organizationRepository;
        this.personRepository = personRepository;
        this.changeLogRepository = changeLogRepository;
    }

    @Override
    public Health health() {
        try {
            long orgs = organizationRepository.countAll();
            long persons = personRepository.countAll();
            long latestSeq = changeLogRepository.latestSeq();
            return Health.up()
                .withDetail("organizations", orgs)
                .withDetail("persons", persons)
                .withDetail("latestChangeSeq", latestSeq)
                .build();
        } catch (DataAccessException ex) {
            return Health.down().withDetail("error", "DB_UNAVAILABLE").build();
        }
    }
}
