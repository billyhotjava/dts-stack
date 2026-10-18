// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { expect, it, vi } from "vitest";
import type { ModelPackageJson } from "@/api/modelSpecImportApi";
import { kitSourcesToCheck, ReverseImportKitFreshness } from "./ReverseImportKitFreshness";

const check = vi.hoisted(() => vi.fn());
vi.mock("@/api/modelSpecImportApi", () => ({ checkOfflineKitFreshness: check }));
(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const modelPackage = {
	sources: [
		{
			dbtUniqueId: "source.pm.ods.budget",
			name: "budget",
			assetKey: "asset-1",
			columns: [{ name: "id" }, { name: "amount" }],
		},
		{ dbtUniqueId: "source.pm.ods.handmade", name: "handmade", columns: [{ name: "x" }] },
		{ dbtUniqueId: "source.pm.ods.unused", name: "unused", assetKey: "asset-2", columns: [] },
	],
	models: [],
} as unknown as ModelPackageJson;

it("checks only kit sources the selection needs", () => {
	expect(kitSourcesToCheck(modelPackage, ["source.pm.ods.budget", "source.pm.ods.handmade"])).toEqual([
		{ assetKey: "asset-1", name: "budget", columns: ["id", "amount"] },
	]);
});

it("shows stale kit sources once per selection and stays silent without kit sources", async () => {
	check.mockResolvedValue({
		checkedSources: 1,
		findings: [
			{
				severity: "WARNING",
				code: "MODEL_OFFLINE_KIT_COLUMNS_REMOVED",
				source: "budget",
				columns: ["amount"],
				message: "来源 budget 的字段 amount 在平台上已不存在",
			},
		],
	});
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	const sources = kitSourcesToCheck(modelPackage, ["source.pm.ods.budget"]);
	try {
		await act(async () => root.render(<ReverseImportKitFreshness planId="plan-1" sources={sources} />));
		await act(async () => root.render(<ReverseImportKitFreshness planId="plan-1" sources={[...sources]} />));
		expect(check).toHaveBeenCalledTimes(1);
		expect(check).toHaveBeenCalledWith("plan-1", [{ assetKey: "asset-1", name: "budget", columns: ["id", "amount"] }]);
		expect(host.querySelector('[role="alert"]')?.textContent).toContain("amount 在平台上已不存在");

		await act(async () => root.render(<ReverseImportKitFreshness planId="plan-1" sources={[]} />));
		expect(host.textContent).toBe("");
	} finally {
		act(() => root.unmount());
		host.remove();
	}
});
