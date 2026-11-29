package com.yuzhi.dts.platform.service.infra.dto;

import jakarta.validation.constraints.NotBlank;

public record YonbipOpmCredentialRequest(
    @NotBlank(message = "请输入账套编码（biz_center）") String bizCenter,
    @NotBlank(message = "请输入应用编码（client_id）") String clientId,
    @NotBlank(message = "请输入应用密钥（client_secret）") String clientSecret,
    @NotBlank(message = "请输入用友单行 Base64 RSA 公钥") String publicKey,
    String requestBody
) {
    @Override
    public String toString() {
        return (
            "YonbipOpmCredentialRequest[" +
            "bizCenter=" +
            bizCenter +
            ", clientId=" +
            clientId +
            ", clientSecret=***" +
            ", publicKey=***" +
            ", customBody=" +
            (requestBody != null && !requestBody.isBlank() && !"{}".equals(requestBody.trim())) +
            "]"
        );
    }
}
