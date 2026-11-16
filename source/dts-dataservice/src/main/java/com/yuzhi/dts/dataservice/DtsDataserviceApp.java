package com.yuzhi.dts.dataservice;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * dts-dataservice: serves third-party systems from its own database (Sprint-110 ADR-1/ADR-2).
 *
 * <p>Runtime dependencies are dts-pg (own database {@code dts_dataservice}) and, best effort, the
 * dts-admin internal export API for snapshot refresh and audit delivery. Neither dts-admin nor
 * dts-platform being down may block the open API.</p>
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class DtsDataserviceApp {

    public static void main(String[] args) {
        SpringApplication.run(DtsDataserviceApp.class, args);
    }
}
