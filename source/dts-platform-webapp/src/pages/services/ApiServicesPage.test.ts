// @vitest-environment jsdom

import { describe, expect, it } from "vitest";
import { formatPreviewAsCsv, formatPreviewAsJson, formatPreviewAsXml, suggestApiCode } from "./ApiServicesPage";

describe("suggestApiCode", () => {
	it("derives a readable code from the dataset table name", () => {
		expect(suggestApiCode("v_svc_contract_subject")).toBe("contract_subject");
		expect(suggestApiCode("ods.Contract-Fee")).toBe("ods.contract-fee");
		expect(suggestApiCode("dwd contract fee")).toBe("dwd_contract_fee");
	});

	it("gives no suggestion when the name cannot become a valid code", () => {
		expect(suggestApiCode("合同主表")).toBeUndefined();
		expect(suggestApiCode("")).toBeUndefined();
		expect(suggestApiCode(undefined)).toBeUndefined();
	});
});

describe("API preview formatters (Sprint113 S8/T01)", () => {
	it("formats rows as RFC 4180 CSV with quoting and doubled quotes", () => {
		const csv = formatPreviewAsCsv(
			["id", "title", "note"],
			[
				{ id: 1, title: 'A, "quoted"', note: "line1\nline2" },
				{ id: 2, title: "plain", note: null },
			],
		);
		expect(csv).toBe('id,title,note\r\n1,"A, ""quoted""","line1\nline2"\r\n2,plain,');
	});

	it("formats preview result as escaped XML", () => {
		const xml = formatPreviewAsXml({
			code: "contract_summary",
			name: "合同 & 金额 <测试>",
			headers: ["name", "expr"],
			rows: [{ name: 'A "1"', expr: "x < y & z > '0'" }],
		});
		expect(xml).toContain('<?xml version="1.0" encoding="UTF-8"?>');
		expect(xml).toContain("<name>合同 &amp; 金额 &lt;测试&gt;</name>");
		expect(xml).toContain('<col name="name">A &quot;1&quot;</col>');
		expect(xml).toContain('<col name="expr">x &lt; y &amp; z &gt; &apos;0&apos;</col>');
	});

	it("formats preview result as JSON envelope", () => {
		const json = JSON.parse(
			formatPreviewAsJson({ code: "demo", name: "Demo", headers: ["a"], rows: [{ a: 1 }], rowCount: 1 }),
		);
		expect(json.status).toBe(200);
		expect(json.data.code).toBe("demo");
		expect(json.data.rows).toEqual([{ a: 1 }]);
	});
});
