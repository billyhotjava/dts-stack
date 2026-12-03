// @vitest-environment jsdom
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { act, createElement } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import type { ScreenConfig } from "../types";
import { ImportPreviewModal, resolveImportClassification } from "./ImportPreviewModal";

Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });

beforeAll(() => {
	Object.defineProperty(window, "matchMedia", {
		configurable: true,
		value: () => ({
			matches: false,
			addListener() {},
			removeListener() {},
			addEventListener() {},
			removeEventListener() {},
		}),
	});
});

let root: Root | null = null;
afterEach(() => {
	act(() => root?.unmount());
	root = null;
	document.body.innerHTML = "";
});

const baseSpec: ScreenConfig = {
	id: "",
	name: "模板导入大屏",
	width: 1920,
	height: 1080,
	backgroundColor: "#0d1b2a",
	components: [],
};

describe("TemplateGallery import-and-create-screen classification", () => {
	it("resolves valid classification values and safely defaults to INTERNAL", () => {
		expect(resolveImportClassification("public")).toBe("PUBLIC");
		expect(resolveImportClassification(" SECRET ")).toBe("SECRET");
		expect(resolveImportClassification("confidential")).toBe("CONFIDENTIAL");
		expect(resolveImportClassification("invalid", "internal")).toBe("INTERNAL");
		expect(resolveImportClassification(undefined, null, "", "UNKNOWN")).toBe("INTERNAL");
	});

	it("shows classification selector when creating a screen from template import and forwards chosen value", () => {
		const onConfirm = vi.fn();
		root = createRoot(document.body.appendChild(document.createElement("div")));
		act(() => {
			root?.render(
				createElement(ImportPreviewModal, {
					isOpen: true,
					onClose: vi.fn(),
					fileName: "prod-template.json",
					parsedSpec: baseSpec,
					validation: { errors: [], warnings: [] },
					resourcesInlined: false,
					inlinedResourceCount: 0,
					mode: "marketplace",
					showClassificationSelect: true,
					defaultClassification: "INTERNAL",
					onConfirm,
				}),
			);
		});

		// Default marketplace action is register-template, so classification selector is hidden
		expect(document.querySelector('[data-testid="import-preview-classification"]')).toBeNull();

		// Switch action to create-screen
		const createRadio = document.querySelector<HTMLInputElement>('input[type="radio"][value="create-screen"]');
		expect(createRadio).not.toBeNull();
		act(() => {
			createRadio?.click();
		});

		const select = document.querySelector<HTMLSelectElement>(
			'[data-testid="import-preview-classification"] select',
		);
		expect(select).not.toBeNull();
		expect(select?.value).toBe("INTERNAL");

		// Change to SECRET and confirm
		act(() => {
			if (select) {
				const setter = Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, "value")?.set;
				setter?.call(select, "SECRET");
				select.dispatchEvent(new Event("change", { bubbles: true }));
			}
		});

		const okBtn = [...document.querySelectorAll("button")].find((btn) => btn.textContent?.includes("确认导入"));
		expect(okBtn).toBeDefined();
		act(() => {
			okBtn?.click();
		});

		expect(onConfirm).toHaveBeenCalledWith("create-screen", { classification: "SECRET" });
	});

	it("wires showClassificationSelect and classification payload in TemplateGallery.tsx", () => {
		const src = readFileSync(
			resolve(process.cwd(), "src/analytics/pages/screens/components/TemplateGallery.tsx"),
			"utf8",
		);
		expect(src).toContain("showClassificationSelect");
		expect(src).toContain("resolveImportClassification(");
		expect(src).toContain("classification,");
		expect(src).toContain("analyticsApi.createScreen(spec)");
	});
});
