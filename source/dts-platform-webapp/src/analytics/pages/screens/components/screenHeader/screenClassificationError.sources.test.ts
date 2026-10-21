import { describe, expect, it } from "vitest";
import { getScreenClassificationErrorMessage } from "./screenClassificationError";

describe("S10DC-186 classification failures", () => {
    it.each(["message", "detail"])("shows a recognized source problem from %s", (field) => {
        const reason = "大屏有未完成的数据来源，请先绑定数据库或补全资产身份：components[17]「设备采购甘特」:sql:未绑定有效数据库";
        expect(getScreenClassificationErrorMessage({
            status: 409, bodyText: JSON.stringify({ error: "Conflict", [field]: reason }),
        })).toBe("密级修改失败：" + reason);
    });
    it("explains an upstream classification still being calculated", () => {
        const reason = "大屏引用的数据来源密级尚未确定，请等待上游密级传播后重试";
        expect(getScreenClassificationErrorMessage({
            status: 409, bodyText: JSON.stringify({ message: reason }),
        })).toBe("密级修改失败：" + reason);
    });
    it("explains an invalid SQL source rather than asking for a refresh", () => {
        const reason = "大屏数据来源无法识别：设备采购甘特 来源表无法唯一确认";
        expect(getScreenClassificationErrorMessage({ status: 409, bodyText: JSON.stringify({ message: reason }) }))
            .toBe("密级修改失败：" + reason);
    });
    it("distinguishes insufficient caller clearance from screen ownership", () => {
        const message = getScreenClassificationErrorMessage({
            status: 403, bodyText: JSON.stringify({ error: "requested classification exceeds caller classification" }),
        });
        expect(message).toContain("账号");
        expect(message).not.toContain("所有者");
    });
    it("does not display an arbitrary backend message", () => {
        const message = getScreenClassificationErrorMessage({
            status: 409, bodyText: JSON.stringify({ message: "private-table:token" }),
        });
        expect(message).not.toContain("private-table");
        expect(message).toContain("刷新大屏");
    });
});
