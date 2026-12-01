package com.yuzhi.dts.platform.repository.security;

import com.yuzhi.dts.platform.domain.security.SecuritySensitiveRule;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface SecuritySensitiveRuleRepository extends JpaRepository<SecuritySensitiveRule, UUID> {
    List<SecuritySensitiveRule> findByEnabledTrueOrderByCodeAsc();

    Optional<SecuritySensitiveRule> findByCodeIgnoreCase(String code);
}
