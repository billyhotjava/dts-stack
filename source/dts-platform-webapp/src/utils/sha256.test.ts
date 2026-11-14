import { createHash } from "node:crypto";
import { describe, expect, it } from "vitest";
import { sha256Hex, sha256HexFallback } from "./sha256";

describe("sha256Hex", () => {
	it("matches Node crypto SHA-256 across empty, ASCII, UTF-8, and multi-block payloads", async () => {
		const samples = [
			"",
			"abc",
			"dimension-model-actor-v2:xiezm",
			"中文数据资产治理与血缘追踪payload-0123456789",
			"x".repeat(512),
		];
		for (const sample of samples) {
			const expected = createHash("sha256").update(sample, "utf8").digest("hex");
			expect(sha256HexFallback(new TextEncoder().encode(sample))).toBe(expected);
			await expect(sha256Hex(sample)).resolves.toBe(expected);
		}
	});
});
