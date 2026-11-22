// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ModelSpecImportPreview } from "@/api/modelSpecImportApi";
import { GenerateStep } from "./ReverseImportGenerateStep";

vi.mock("./ReverseImportPreviewItemsTable", () => ({ PreviewItemsTable: () => <div>preview-table</div> }));
vi.mock("./ReverseImportRetirements", () => ({ ReverseImportRetirements: () => null }));

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	host = document.createElement("div");
	document.body.append(host);
	root = createRoot(host);
});

afterEach(async () => {
	await act(async () => root.unmount());
	host.remove();
});

const blockedDomainPreview = {
	runId: "run-1",
	planId: "plan-1",
	previewHash: "hash",
	status: "BLOCKED",
	summary: { total: 2, ready: 0, create: 0, update: 0, skip: 0, conflict: 0, blocked: 2 },
	items: [
		{
			dbtUniqueId: "model.pm.dim_a",
			action: "BLOCKED",
			conversionMode: "DBT_BACKED",
			proposedModelSpec: { layer: "DWD", domainId: null },
			issues: [
				{
					code: "MODEL_IMPORT_CONVERSION_BLOCKED",
					severity: "ERROR",
					fieldPath: "$.context.domainMappings.PM",
					modelUniqueId: "model.pm.dim_a",
					message: "没有与模型包数据域编码对应的数据域",
				},
			],
		},
		{
			dbtUniqueId: "model.pm.dim_b",
			action: "BLOCKED",
			conversionMode: "DBT_BACKED",
			proposedModelSpec: { layer: "DWD", domainId: null },
			issues: [
				{
					code: "MODEL_SPEC_DOMAIN_REQUIRED",
					severity: "WARNING",
					fieldPath: "$.package.models[model.pm.dim_b].domainId",
					modelUniqueId: "model.pm.dim_b",
					message: "Required field is missing",
				},
			],
		},
	],
} as unknown as ModelSpecImportPreview;

it("lets the operator assign an active data domain and re-preview when preview models lack a valid domain", async () => {
	const applyDomain = vi.fn();
	await act(async () =>
		root.render(
			<GenerateStep
				canMaintain
				canRepreviewWithDomain
				conflictResolutions={{}}
				domains={[
					{ domainId: "domain-pm", name: "项目管理域", code: "PM" },
					{ domainId: "domain-fin", name: "财务域", code: "FIN" },
				]}
				fieldResolutions={{}}
				onApplyDomainAndRepreview={applyDomain}
				onConflictResolution={() => {}}
				onFieldResolution={() => {}}
				planId="plan-1"
				preview={blockedDomainPreview}
				projectKey="pm"
				repreviewing={false}
				requestedSelection={["model.pm.dim_a", "model.pm.dim_b"]}
				selected={[]}
			/>,
		),
	);

	const select = host.querySelector('select[aria-label="指定数据域并重新预览"]') as HTMLSelectElement;
	expect(select).not.toBeNull();
	expect([...select.options].map((option) => option.textContent)).toEqual(["请选择数据域", "项目管理域", "财务域"]);

	const submit = [...host.querySelectorAll("button")].find((button) =>
		button.textContent?.includes("应用数据域并重新预览"),
	) as HTMLButtonElement;
	expect(submit.disabled).toBe(true);

	await act(async () => {
		select.value = "domain-pm";
		select.dispatchEvent(new Event("change", { bubbles: true }));
	});
	expect(submit.disabled).toBe(false);

	await act(async () => submit.click());
	expect(applyDomain).toHaveBeenCalledWith("domain-pm");
});

it("explains how to re-upload when a restored preview lacks an inspection session", async () => {
	await act(async () =>
		root.render(
			<GenerateStep
				canMaintain
				canRepreviewWithDomain={false}
				conflictResolutions={{}}
				domains={[{ domainId: "domain-pm", name: "项目管理域", code: "PM" }]}
				fieldResolutions={{}}
				onApplyDomainAndRepreview={() => {}}
				onConflictResolution={() => {}}
				onFieldResolution={() => {}}
				planId="plan-1"
				preview={blockedDomainPreview}
				projectKey="pm"
				repreviewing={false}
				requestedSelection={[]}
				selected={[]}
			/>,
		),
	);

	expect(host.querySelector('select[aria-label="指定数据域并重新预览"]')).toBeNull();
	expect(host.textContent).toContain("重新上传 dbt 包");
});
