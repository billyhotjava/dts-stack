package com.yuzhi.dts.platform.security.modeling;

import com.yuzhi.dts.platform.security.GovernanceRoleAliases;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayException;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.stereotype.Service;

@Service
public class ModelingIdentityService {
    private final AdminDirectoryGateway directory;
    public ModelingIdentityService(AdminDirectoryGateway directory) { this.directory = directory; }

    public ModelingUser resolve(String id) {
        if (id == null || id.isBlank()) throw new ModelingIdentityException(401, "MODELING_REAUTHENTICATION_REQUIRED", "请重新登录后进入数据建模");
        ModelingUser user;
        try {
            user = directory.currentModelingUser(id);
        } catch (AdminGatewayException ex) {
            if (Integer.valueOf(404).equals(ex.getUpstreamStatus())) throw inactive();
            throw unavailable();
        } catch (RuntimeException ex) { throw unavailable(); }
        if (user == null || !id.equals(user.id()) || user.roles() == null || user.enabled() == null || user.username() == null) throw unavailable();
        if (!user.enabled()) throw inactive();
        ModelingUser normalizedUser = normalizeUser(user);
        if (!ModelingIdentity.isAuthor(normalizedUser)) throw new ModelingIdentityException(403, "MODELING_ROLE_REQUIRED", "当前账号不具备数据建模权限");
        return normalizedUser;
    }

    /** Trusted caller supplies a previously sealed stable ID; never a request-body actor. */
    public <T> T asCurrentUser(String id, Supplier<T> action) {
        return withIdentity(resolve(id), action);
    }

    private Scope openIdentity(ModelingUser user) {
        var previous = SecurityContextHolder.getContext();
        var previousUser = ModelingIdentity.optional().orElse(null);
        ModelingUser normalizedUser = normalizeUser(user);
        List<String> canonicalRoles = normalizedUser.roles() == null ? List.of() : normalizedUser.roles();
        java.util.Collection<org.springframework.security.core.GrantedAuthority> authorities = canonicalRoles.stream().<org.springframework.security.core.GrantedAuthority>map(SimpleGrantedAuthority::new).toList();
        Map<String, Object> attributes = new HashMap<>();
        attributes.put("sub", normalizedUser.id());
        attributes.put("directory_user_id", normalizedUser.id());
        attributes.put("preferred_username", normalizedUser.username());
        attributes.put("username", normalizedUser.username());
        attributes.put("roles", canonicalRoles);
        if (normalizedUser.deptCode() != null) attributes.put("dept_code", normalizedUser.deptCode());
        if (normalizedUser.personnelLevel() != null) attributes.put("personnel_level", normalizedUser.personnelLevel());
        var principal = new DefaultOAuth2AuthenticatedPrincipal(normalizedUser.username(), attributes, authorities);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, authorities));
        SecurityContextHolder.setContext(context);
        ModelingIdentity.set(normalizedUser);
        return () -> {
            ModelingIdentity.set(previousUser);
            SecurityContextHolder.setContext(previous);
        };
    }

    private static ModelingUser normalizeUser(ModelingUser user) {
        if (user == null || user.roles() == null) {
            return user;
        }
        List<String> canonicalRoles = canonicalRoles(user.roles());
        if (Objects.equals(canonicalRoles, user.roles())) {
            return user;
        }
        return new ModelingUser(
            user.id(),
            user.username(),
            user.displayName(),
            user.deptCode(),
            user.deptName(),
            canonicalRoles,
            user.enabled(),
            user.personnelLevel()
        );
    }

    private static List<String> canonicalRoles(List<String> roles) {
        if (roles == null || roles.isEmpty()) {
            return List.of();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String role : roles) {
            if (role == null || role.isBlank()) {
                continue;
            }
            String upper = role.trim().replace('-', '_').replace(' ', '_').toUpperCase(Locale.ROOT);
            normalized.add(upper.startsWith("ROLE_") ? upper : "ROLE_" + upper);
        }
        return GovernanceRoleAliases.withCanonicalRoles(List.copyOf(normalized));
    }

    public Scope openCurrentUser(String id) { return openIdentity(resolve(id)); }
    public <T> T withIdentity(ModelingUser user, Supplier<T> action) {
        try (Scope scope = openIdentity(user)) { return action.get(); }
    }
    public interface Scope extends AutoCloseable { @Override void close(); }

    private static ModelingIdentityException inactive() { return new ModelingIdentityException(401, "MODELING_IDENTITY_INACTIVE", "账号已停用或不存在，请重新登录"); }
    private static ModelingIdentityException unavailable() { return new ModelingIdentityException(503, "MODELING_IDENTITY_UNAVAILABLE", "当前用户目录不可用，请稍后重试"); }
}
