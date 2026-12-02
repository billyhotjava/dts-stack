package com.yuzhi.dts.dataservice.web;

import java.util.List;

/** The signed-in DTS user, as injected by Traefik platform-forward-auth (ADR-10). */
public record Operator(
    String username,
    String displayName,
    List<String> roles,
    String clientIp,
    String userAgent,
    String targetIp,
    String requestUri,
    String httpMethod
) {
    public static final String REQUEST_ATTRIBUTE = Operator.class.getName();

    public Operator(String username, String displayName, List<String> roles, String clientIp, String userAgent) {
        this(username, displayName, roles, clientIp, userAgent, null, null, null);
    }
}
