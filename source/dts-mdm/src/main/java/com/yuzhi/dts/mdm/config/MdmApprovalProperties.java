package com.yuzhi.dts.mdm.config;

import com.yuzhi.dts.mdm.domain.MdmApproval.Provider;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Approval channel for newly submitted versions (D-MDM-11). Existing tickets keep the provider they were opened with. */
@ConfigurationProperties(prefix = "dts.mdm.approval")
public class MdmApprovalProperties {

    public static final String GATEWAY_SERVICE = "dts-approval-gateway";

    private Provider provider = Provider.BUILTIN;

    public Provider getProvider() {
        return provider;
    }

    public void setProvider(Provider provider) {
        this.provider = provider == null ? Provider.BUILTIN : provider;
    }
}
