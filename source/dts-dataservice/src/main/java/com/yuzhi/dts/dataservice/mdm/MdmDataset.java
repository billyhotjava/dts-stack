package com.yuzhi.dts.dataservice.mdm;

/** Snapshot datasets kept in {@code ds_snapshot_state}. */
public enum MdmDataset {
    DEPTS("mdm.depts", "depts"),
    USERS("mdm.users", "users");

    private final String key;
    private final String exportPath;

    MdmDataset(String key, String exportPath) {
        this.key = key;
        this.exportPath = exportPath;
    }

    public String key() {
        return key;
    }

    /** Path segment of the dts-admin internal export. */
    public String exportPath() {
        return exportPath;
    }
}
