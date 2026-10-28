// @vitest-environment jsdom
import { act, createElement } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import type { ScreenConfig } from "../types";
import { ImportPreviewModal } from "./ImportPreviewModal";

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

const spec: ScreenConfig = {
	id: "",
	name: "设备跟踪",
	width: 1920,
	height: 1080,
	backgroundColor: "#000",
	components: [],
};

function render(extra: Record<string, unknown>) {
	root = createRoot(document.body.appendChild(document.createElement("div")));
	act(() =>
		root?.render(
			createElement(ImportPreviewModal, {
				isOpen: true,
				onClose: vi.fn(),
				fileName: "r4.json",
				parsedSpec: spec,
				validation: { errors: [], warnings: [] },
				resourcesInlined: false,
				inlinedResourceCount: 0,
				mode: "list",
				onConfirm: vi.fn(),
				...extra,
			}),
		),
	);
}

describe("ImportPreviewModal same-source screens (F1-T04)", () => {
	it("offers to merge into a screen of the same source and keeps create-screen", () => {
		const onMergeInto = vi.fn();
		render({
			onMergeInto,
			sameSourceScreens: [
				{ screenId: 3, screenName: "设备跟踪大屏", revision: "r3", importedAt: "2026-10-26T05:20:00Z" },
			],
		});
		expect(document.body.textContent).toContain("现场已有同来源大屏");
		expect(document.body.textContent).toContain("设备跟踪大屏（上次导入 r3，2026-10-26）");
		expect(document.body.textContent).toContain("创建为新大屏");
		act(() =>
			[...document.querySelectorAll("button")].find((button) => button.textContent === "合并到该大屏")?.click(),
		);
		expect(onMergeInto).toHaveBeenCalledWith(3);
	});

	it("shows the lookup and nothing when no screen has the same source", () => {
		render({ onMergeInto: vi.fn(), sameSourceLoading: true });
		expect(document.body.textContent).toContain("正在查找同来源大屏…");
		act(() => root?.unmount());
		document.body.innerHTML = "";
		render({ onMergeInto: vi.fn(), sameSourceScreens: [] });
		expect(document.querySelector('[data-testid="same-source-screens"]')).toBeNull();
	});
});
