package com.yuzhi.dts.analytics.service.projectcockpit;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "dts.analytics.project-cockpit.warehouse")
public class ProjectCockpitWarehouseProperties {

    private boolean enabled;
    private java.util.UUID platformSourceId;
    private String url;
    private String username;
    private String password;
    private String driverClassName;

    public java.util.UUID getPlatformSourceId() {
        return platformSourceId;
    }

    public void setPlatformSourceId(java.util.UUID platformSourceId) {
        this.platformSourceId = platformSourceId;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public String getDriverClassName() {
        return driverClassName;
    }

    public void setDriverClassName(String driverClassName) {
        this.driverClassName = driverClassName;
    }
}
