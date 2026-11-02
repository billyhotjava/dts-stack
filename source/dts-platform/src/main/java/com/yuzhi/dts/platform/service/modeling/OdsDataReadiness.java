package com.yuzhi.dts.platform.service.modeling;

import java.util.Set;

/** Data availability cannot hide pending structural preparation or an ownership failure. */
public final class OdsDataReadiness {
    private OdsDataReadiness() {}
    public static boolean ready(OdsPreparationService.Preparation preparation) {
        return preparation.managed() && preparation.action()==OdsSchemaDiff.Action.REUSE &&
            preparation.blockers().isEmpty() &&
            Set.of("READY_CONFIRMED","READY_INGESTED","READY_EMPTY").contains(preparation.dataState());
    }
}
