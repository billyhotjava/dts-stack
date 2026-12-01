package com.yuzhi.dts.platform.service.development.dto;

public record ScriptRunRequest(Integer versionNo, Integer timeoutSeconds) {
    public ScriptRunRequest(Integer versionNo) {
        this(versionNo, null);
    }
}
