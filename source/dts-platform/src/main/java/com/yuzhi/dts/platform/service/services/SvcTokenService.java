package com.yuzhi.dts.platform.service.services;

import com.yuzhi.dts.platform.domain.service.SvcToken;
import com.yuzhi.dts.platform.repository.service.SvcTokenRepository;
import com.yuzhi.dts.platform.service.services.dto.TokenCreationResultDto;
import com.yuzhi.dts.platform.service.services.dto.TokenInfoDto;
import jakarta.persistence.EntityNotFoundException;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/** Internal service tokens ({@code service:<name>}). Personal tokens were removed in Sprint110 F6 (D2). */
@Service
@Transactional(readOnly = true)
public class SvcTokenService {

    private final SvcTokenRepository repository;

    public SvcTokenService(SvcTokenRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public TokenCreationResultDto createServiceToken(String operator, String serviceName, long ttlDays) {
        if (!StringUtils.hasText(serviceName)) {
            throw new IllegalArgumentException("serviceName不能为空");
        }
        String normalizedService = serviceName.trim();
        if (!normalizedService.matches("[A-Za-z0-9._-]+")) {
            throw new IllegalArgumentException("serviceName格式不合法");
        }
        String plain = SvcTokenHasher.generatePlainToken();
        String hint = SvcTokenHasher.buildHint(plain);
        String hash = SvcTokenHasher.hashToken(plain);

        SvcToken entity = new SvcToken();
        entity.setTokenHash(hash);
        entity.setTokenHint(hint);
        entity.setExpiresAt(Instant.now().plusSeconds(ttlDays * 24 * 3600));
        entity.setRevoked(Boolean.FALSE);
        entity.setCreatedBy("service:" + normalizedService);
        entity.setLastModifiedBy(StringUtils.hasText(operator) ? operator : "system");
        SvcToken saved = repository.save(entity);
        return new TokenCreationResultDto(toDto(saved), plain);
    }

    @Transactional
    public void revokeServiceToken(UUID id) {
        SvcToken token = repository.findById(id).orElseThrow(EntityNotFoundException::new);
        if (!StringUtils.hasText(token.getCreatedBy()) || !token.getCreatedBy().trim().startsWith("service:")) {
            throw new EntityNotFoundException("Token not found");
        }
        token.setRevoked(Boolean.TRUE);
        repository.save(token);
    }

    @Transactional(readOnly = true)
    public SvcToken validatePlainToken(String plainToken) {
        if (!StringUtils.hasText(plainToken)) {
            return null;
        }
        String hash = SvcTokenHasher.hashToken(plainToken.trim());
        SvcToken token = repository.findFirstByTokenHashAndRevokedFalse(hash).orElse(null);
        if (token == null) {
            return null;
        }
        if (token.getExpiresAt() != null && token.getExpiresAt().isBefore(Instant.now())) {
            return null;
        }
        return token;
    }

    private TokenInfoDto toDto(SvcToken token) {
        return new TokenInfoDto(token.getId(), token.getTokenHint(), token.getExpiresAt(), Boolean.TRUE.equals(token.getRevoked()), token.getCreatedDate());
    }
}
