package com.yuzhi.dts.platform.web.rest.development;

import com.yuzhi.dts.platform.repository.compute.DevNotebookSessionRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.SecurityUtils;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Check the current platform identity on every Hub request, including the WebSocket upgrade. */
@RestController
public class NotebookForwardAuthResource {

    private static final Set<String> DEVELOPERS = Set.of(AuthoritiesConstants.CATALOG_MAINTAINERS);
    private final DevNotebookSessionRepository sessions;

    public NotebookForwardAuthResource(DevNotebookSessionRepository sessions) {
        this.sessions = sessions;
    }

    @GetMapping("/api/forward-auth/notebooks")
    public ResponseEntity<Void> authorizeNotebook(Authentication authentication, @RequestHeader("X-Forwarded-Uri") String uri) {
        String username = SecurityUtils.getCurrentUserLogin().orElse(null);
        if (authentication == null || !authentication.isAuthenticated() || username == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        String roles = authentication.getAuthorities().stream().map(GrantedAuthority::getAuthority)
            .filter(DEVELOPERS::contains).collect(Collectors.joining(","));
        if (roles.isEmpty() || !isOwnedNotebookPath(uri, username)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return ResponseEntity.ok().header("X-DTS-User", username).header("X-DTS-Roles", roles).build();
    }

    private boolean isOwnedNotebookPath(String forwardedUri, String username) {
        URI uri;
        try {
            uri = new URI(forwardedUri);
        } catch (URISyntaxException invalid) {
            return false;
        }
        String path = uri.getPath();
        if (uri.isAbsolute() || uri.getAuthority() != null || path == null || path.contains("//") || path.contains("\\")
            || path.contains("/../") || path.contains("/./") || path.endsWith("/..") || path.endsWith("/.")) {
            return false;
        }
        if (path.equals("/jupyter") || path.equals("/jupyter/")) {
            return true;
        }
        if (!path.startsWith("/jupyter/")) {
            return false;
        }
        if (!path.startsWith("/jupyter/user/") && !path.startsWith("/jupyter/hub/user/")) {
            return path.startsWith("/jupyter/hub/") || path.startsWith("/jupyter/static/");
        }
        String[] parts = path.substring(path.indexOf("/user/") + "/user/".length()).split("/", 3);
        return parts.length >= 2 && username.equals(parts[0]) && !parts[1].isBlank()
            && sessions.existsByUsernameAndServerNameAndStatus(username, parts[1], "RUNNING");
    }
}
