import { describe, expect, it } from "vitest";
import type { WarehousePlanSourceBindingView } from "@/api/warehousePlanApi";
import { exportSourceMappingSheet, importSourceMappingSheet } from "./importSourceMappingCsv";

const source = (bindingId: string, assetId: string, status = "CONFIRMED") =>
	({
		bindingId,
		locator: { assetId },
		confirmationStatus: status,
		resolutionStatus: "AVAILABLE",
		freshness: "CURRENT",
	}) as unknown as WarehousePlanSourceBindingView;

const relations = [
	["source.pm.ods.budget", "budget", "asset-kit"],
	["source.pm.ods.risk", "risk"],
	["source.pm.crm.risk", "risk"],
] as const;
const sources = [
	source("b-budget", "asset-kit"),
	source("b-risk", "asset-risk"),
	source("b-crm", "asset-crm"),
	source("b-draft", "asset-draft", "DRAFT"),
];
const sheet = (rows: string[]) => ["source_name,table_name,asset_key", ...rows].join("\n");

describe("source mapping sheet", () => {
	it("exports required sources with known asset keys and maps uploaded rows above automatic matching", () => {
		const exported = exportSourceMappingSheet([...relations], sources, { "source.pm.ods.risk": "b-risk" });
		expect(exported.startsWith("﻿")).toBe(true);
		expect(exported).toContain("ods,budget,asset-kit");
		expect(exported).toContain("ods,risk,asset-risk");
		expect(exported).toContain("crm,risk,");

		const result = importSourceMappingSheet(
			exported.replace("crm,risk,", "crm,risk,ASSET-CRM"),
			[...relations],
			sources,
			{
				"source.pm.ods.risk": "b-risk",
			},
		);
		expect(result).toEqual({
			ok: true,
			applied: { "source.pm.ods.budget": "b-budget", "source.pm.crm.risk": "b-crm" },
			keptExisting: [],
		});
	});

	it("never overrides a source already chosen on the page", () => {
		const result = importSourceMappingSheet(sheet(["ods,risk,asset-crm"]), [...relations], sources, {
			"source.pm.ods.risk": "b-risk",
		});
		expect(result).toEqual({ ok: true, applied: {}, keptExisting: ["ods.risk"] });
	});

	it("rejects the whole sheet when any row is wrong", () => {
		const result = importSourceMappingSheet(
			sheet(["ods,budget,asset-kit", "ods,unknown,asset-kit", "ods,risk,asset-draft", "ods,budget,asset-kit"]),
			[...relations],
			[...sources, source("b-dup", "asset-kit")],
			{},
		);
		expect(result.ok).toBe(false);
		if (result.ok) return;
		expect(result.errors).toEqual([
			"第 2 行：资产 asset-kit 对应多个已确认来源，请在页面上明确选择",
			"第 3 行：来源 ods.unknown 不是所选模型需要的来源",
			"第 4 行：资产 asset-draft 不是当前规划已确认且可用的来源",
			"第 5 行：来源 ods.budget 重复",
		]);
		expect(importSourceMappingSheet("a,b\n1,2", [...relations], sources, {})).toEqual({
			ok: false,
			errors: ["缺少列：source_name、table_name、asset_key"],
		});
	});

	it("escapes formula-like cells on export and reads them back", () => {
		const exported = exportSourceMappingSheet([["source.pm.ods.=cmd", "=cmd", "asset-kit"]], sources, {});
		expect(exported).toContain("'=cmd");
		expect(importSourceMappingSheet(exported, [["source.pm.ods.=cmd", "=cmd", "asset-kit"]], sources, {})).toEqual({
			ok: true,
			applied: { "source.pm.ods.=cmd": "b-budget" },
			keptExisting: [],
		});
	});
});
