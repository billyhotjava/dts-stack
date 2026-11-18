import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

const styles = readFileSync(new URL("../data-modeling.css", import.meta.url), "utf8");
const inspectionSource = readFileSync(new URL("./ReverseModelingInspectionSteps.tsx", import.meta.url), "utf8");

const tableSource = readFileSync(new URL("./ReverseImportSemanticsTable.tsx", import.meta.url), "utf8");

const ruleBody = (selector: string) => {
	const match = Array.from(styles.matchAll(/([^{}]+)\{([^}]*)\}/g))
		.filter((item) =>
			item[1]
				.split(",")
				.map((value) => value.trim())
				.includes(selector),
		)
		.at(-1);
	expect(match, `missing CSS rule for ${selector}`).toBeDefined();
	return match?.[2] ?? "";
};

describe("reverse-modeling responsive layout contract", () => {
	it("keeps package settings responsive and exposes source registration in the wizard", () => {
		expect(ruleBody(".dmx-import-batch-settings .dmx-mapping-grid")).toContain("minmax(220px, 1fr)");
		expect(ruleBody(".dmx-mapping-grid")).toMatch(/align-items:\s*start/);
		expect(ruleBody(".dmx-mapping-grid label")).toMatch(/align-content:\s*start/);
		expect(inspectionSource).toContain("<ReverseImportSourceRegistration");
		expect(tableSource).toContain("全选可导入模型");
	});
	it("keeps the wizard and body within their route container", () => {
		const wizard = ruleBody(".dmx-reverse-wizard");
		const body = ruleBody(".dmx-wizard-body");

		expect(wizard).toMatch(/width:\s*100%/);
		expect(wizard).toMatch(/min-width:\s*0/);
		expect(body).toMatch(/min-width:\s*0/);
	});

	it("assigns horizontal scrolling to the wide model mapping table", () => {
		const table = ruleBody(".dmx-import-semantics");

		expect(table).toMatch(/width:\s*100%/);
		expect(table).toMatch(/min-width:\s*0/);
		expect(table).toMatch(/max-width:\s*100%/);
		expect(table).not.toMatch(/min-width:\s*1250px/);
		expect(tableSource).toContain('scroll={{ x: 1886, y: "min(480px, 55vh)" }}');
		expect(tableSource).toContain("autoEllipsis={false}");
	});
});

// S10DC-106: a conflict-only preview is BLOCKED even when a row remains selected.
describe("reverse-modeling apply state contract", () => {
	it("guards both the apply handler and button with the server PREVIEWED state", () => {
		const page = readFileSync(new URL("./ReverseModelingPage.tsx", import.meta.url), "utf8");
		expect(page).toContain(
			'if (!canMaintain || busy || fieldChoicesDirty || !selected.length || preview?.status !== "PREVIEWED") return;',
		);
		expect(page).toContain(
			'disabled={!canMaintain || preview?.status !== "PREVIEWED" || !selected.length || fieldChoicesDirty || Boolean(busy)}',
		);
		expect(page).toContain("返回上一步重新生成预览");
	});
});

// S10DC-182: the preview button and request use the same current source resolution.
describe("reverse-modeling source readiness contract", () => {
	it("checks current selected sources and submits the resolved binding IDs", () => {
		const page = readFileSync(new URL("./ReverseModelingPage.tsx", import.meta.url), "utf8");
		expect(page).toContain("sources: planContext.sources");
		expect(page).toContain("sourceMappings: resolvedSourceMappings");
		expect(page).toContain("if (!canMaintain || busy || (!fromRun && (!inspection || previewIssues.length))) return;");
		// S106 F2-T01: the preview sends confirmed key mappings alongside the resolved source bindings.
		expect(page).toContain("domainMappings: requestDomainMappings,");
		expect(page).toContain("keyMappings: previewKeyMappings(keyMappings),");
		expect(page).toContain("disabled={!canMaintain || previewIssues.length > 0 || Boolean(busy)}");
		expect(inspectionSource).toContain("requiredImportSources(inspection.package, selected)");
	});
});

// S106 R08: the wizard delegates polling to the recovery loop instead of a one-shot timer.
describe("reverse-modeling progress recovery contract", () => {
	it("uses the recoverable polling loop and stops it when the page leaves the running attempt", () => {
		const page = readFileSync(new URL("./ReverseModelingPage.tsx", import.meta.url), "utf8");
		expect(page).toContain("followApplyResult(previewRunId,");
		expect(page).toContain("isStopped: () => !active");
	});
});

it("keeps subject-domain empty-state guidance available for package and per-model mappings", () => {
	const batchSource = readFileSync(new URL("./ReverseImportBatchSettings.tsx", import.meta.url), "utf8");
	expect(batchSource).toContain("<ImportSubjectDomainNotice");
	expect(tableSource).toContain("<ImportSubjectDomainNotice");
});

describe("reverse-modeling entry and import history layout", () => {
	it("keeps the empty entry compact with room around its content", () => {
		const entry = ruleBody(".dmx-reverse-entry");
		expect(entry).toMatch(/min-height:\s*240px/);
		expect(entry).toMatch(/padding:\s*32px 20px/);
		expect(entry).not.toContain("560px");
	});
	it("separates the history card and lets its header wrap on narrow screens", () => {
		expect(ruleBody(".dmx-import-history")).toMatch(/margin-top:\s*16px/);
		expect(ruleBody(".dmx-import-history > header")).toMatch(/flex-wrap:\s*wrap/);
		expect(ruleBody(".dmx-import-history__body")).toMatch(/min-width:\s*0/);
		const history = readFileSync(new URL("./ReverseImportDeliveryHistory.tsx", import.meta.url), "utf8");
		expect(history).toContain("scroll={{ x: 760 }}");
		expect(history).toContain("<CompactTable<ImportDeliveryHistory>");
	});
});

it("uses an isolated confirmation stylesheet and exposes separate model and import-status columns", () => {
	expect(inspectionSource).toContain('import "./ReverseImportConfirmation.css"');
	expect(tableSource).toMatch(/title:\s*"模型"/);
	expect(tableSource).toMatch(/title:\s*"导入状态"/);
	const confirmationStyles = readFileSync(new URL("./ReverseImportConfirmation.css", import.meta.url), "utf8");
	expect(confirmationStyles).toContain(".dmx-confirm-report");
	expect(confirmationStyles).toMatch(/justify-items:\s*start/);
	expect(confirmationStyles).toMatch(/vertical-align:\s*top/);
	expect(ruleBody(".dmx-import-semantics .dmx-import-planning-fields")).toContain("repeat(2, minmax(136px, 1fr))");
	expect(confirmationStyles).not.toMatch(/:has\(|\b(?:dvh|svh|lvh)\b/);
});
