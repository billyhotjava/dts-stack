package com.yuzhi.dts.platform.service.infra.dto;

import java.util.Map;

public record YonbipOpmCredentialResult(
    String loginUrl,
    String encryptedClientSecret,
    String tokenPath,
    String expiresInPath,
    String loginMethod,
    String loginContentType,
    String tokenPlacement,
    String tokenHeaderName,
    Map<String, String> defaultHeaders,
    String requestBodyUsed
) {
    @Override
    public String toString() {
        return (
            "YonbipOpmCredentialResult[" +
            "tokenPath=" +
            tokenPath +
            ", expiresInPath=" +
            expiresInPath +
            ", loginMethod=" +
            loginMethod +
            ", loginContentType=" +
            loginContentType +
            ", tokenPlacement=" +
            tokenPlacement +
            ", tokenHeaderName=" +
            tokenHeaderName +
            ", encryptedClientSecret=***" +
            ", loginUrl=***" +
            ", defaultHeaders=***" +
            "]"
        );
    }
}
