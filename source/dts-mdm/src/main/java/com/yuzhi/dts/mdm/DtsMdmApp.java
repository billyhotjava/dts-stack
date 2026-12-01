package com.yuzhi.dts.mdm;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Standalone organization and personnel master data service (V225-F6 / M-1).
 *
 * <p>Owns only its own PostgreSQL database ({@code dts_mdm}) and exposes versioned State-Pull APIs
 * with monotonic {@code change_seq}. It never writes to sibling databases and never blocks sibling
 * services from starting if unavailable.</p>
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class DtsMdmApp {

    public static void main(String[] args) {
        SpringApplication.run(DtsMdmApp.class, args);
    }
}
