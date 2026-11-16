import { describe, expect, it } from "vitest";
import { checkCidr, parseCidrLines } from "./cidr";

describe("checkCidr (Sprint110 IP allowlist editor)", () => {
	it("accepts single addresses and networks", () => {
		expect(checkCidr("10.1.2.3")).toEqual({ ok: true, normalized: "10.1.2.3/32" });
		expect(checkCidr(" 192.168.1.0/24 ")).toEqual({ ok: true, normalized: "192.168.1.0/24" });
		expect(checkCidr("fd00::1")).toEqual({ ok: true, normalized: "fd00::1/128" });
		expect(checkCidr("2001:db8::/32")).toEqual({ ok: true, normalized: "2001:db8::/32" });
	});

	it("rejects malformed values and open-to-all networks", () => {
		expect(checkCidr("").ok).toBe(false);
		expect(checkCidr("10.1.2").ok).toBe(false);
		expect(checkCidr("256.1.1.1").ok).toBe(false);
		expect(checkCidr("10.0.0.0/33").ok).toBe(false);
		expect(checkCidr("10.0.0.0/abc").ok).toBe(false);
		expect(checkCidr("10.0.0.0/8/1").ok).toBe(false);
		expect(checkCidr("example.com").ok).toBe(false);
		expect(checkCidr("0.0.0.0/0")).toEqual({ ok: false, reason: "不允许放开全部地址（/0）" });
		expect(checkCidr("::/0").ok).toBe(false);
	});

	it("parses one entry per line, de-duplicates and reports each bad row", () => {
		const result = parseCidrLines("10.1.2.3\n\n10.1.2.3/32, 10.9.0.0/16\nbad\n0.0.0.0/0");
		expect(result.values).toEqual(["10.1.2.3/32", "10.9.0.0/16"]);
		expect(result.errors.map((e) => e.value)).toEqual(["bad", "0.0.0.0/0"]);
	});
});
