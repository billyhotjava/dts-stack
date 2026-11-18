package com.yuzhi.dts.platform.service.services;

import com.yuzhi.dts.platform.security.policy.DataLevel;

/**
 * Who a data API query runs for (Sprint110 F6). External calls arrive from dts-dataservice on behalf of an external
 * application; {@code maxLevel} is the application's optional highest data level (D1: classification is optional, so
 * {@code null} means "not restricted by level"). Previews from the management page use the signed-in user's level.
 */
public record DataApiCaller(String appCode, DataLevel maxLevel) {
    public static DataApiCaller preview(DataLevel userLevel) {
        return new DataApiCaller(null, userLevel);
    }
}
