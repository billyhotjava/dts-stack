import assert from "node:assert/strict";
import test from "node:test";
import { buildDataSupportSnapshot } from "./dataSupportView.helpers";

const cases = [["MODELED","已构建"],["READY","已构建"],["SUCCESS","已完成"],["EMPTY","无数据"],["DISABLED","未配置"],["MODEL_NOT_INSTALLED","待安装模型"],["SOURCE_BINDING_REQUIRED","待关联来源"],["SOURCE_BINDING_MISMATCH","来源配置不一致"],["AUTH_REQUIRED","请先登录"],["PERMISSION_DENIED","无查看权限"],["AUTHORIZATION_UNAVAILABLE","权限核验暂不可用"],["RESTRICTED_SOURCE","来源受限"],["SOURCE_NOT_RESOLVED","待登记来源"],["SOURCE_CLASSIFICATION_MISSING","待确认密级"],["QUERY_FAILED","查询失败"],["UNRECOGNIZED_INTERNAL_CODE","待确认"],["","未提供"]] as const;

for (const [status, label] of cases) {
    test(`source status ${status || "(missing)"} has a business label and retains its machine code`, () => {
        const snapshot = buildDataSupportSnapshot("", { status }, null, [], [], []);
        assert.equal(snapshot.batchStatus, status);
        assert.equal(snapshot.batchStatusLabel, label);
    });
}
