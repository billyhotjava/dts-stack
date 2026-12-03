// @vitest-environment jsdom
import { act, createElement } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { listScreenImageAssets, type ScreenImageAsset } from "../../../api/screenImageAssetApi";
import { ScreenImageLibraryModal } from "./ScreenImageLibraryModal";

vi.mock("../../../api/screenImageAssetApi", async (importOriginal) => {
	const actual = await importOriginal<typeof import("../../../api/screenImageAssetApi")>();
	return {
		...actual,
		listScreenImageAssets: vi.fn(),
		uploadScreenImageAsset: vi.fn(),
		updateScreenImageAsset: vi.fn(),
		deleteScreenImageAsset: vi.fn(),
	};
});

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

beforeEach(() => {
	vi.mocked(listScreenImageAssets).mockReset();
});

afterEach(async () => {
	await act(async () => root?.unmount());
	root = null;
	document.body.innerHTML = "";
});

describe("ScreenImageLibraryModal canManage UI alignment", () => {
	it("shows edit/delete actions only for assets where canManage is not false", async () => {
		const items: ScreenImageAsset[] = [
			{
				id: "asset-owned",
				filename: "owned.png",
				url: "/api/infra/screen-images/owned.png",
				displayName: "我的背景图",
				category: "BACKGROUND",
				sizeBytes: 2048,
				uploadedBy: "alice",
				canManage: true,
			},
			{
				id: "asset-readonly",
				filename: "readonly.png",
				url: "/api/infra/screen-images/readonly.png",
				displayName: "他人素材",
				category: "ICON",
				sizeBytes: 1024,
				uploadedBy: "bob",
				canManage: false,
			},
		];
		vi.mocked(listScreenImageAssets).mockResolvedValue({
			items,
			page: 0,
			size: 12,
			total: 2,
			totalPages: 1,
		});

		root = createRoot(document.body.appendChild(document.createElement("div")));
		await act(async () => {
			root?.render(
				createElement(ScreenImageLibraryModal, {
					open: true,
					onSelect: vi.fn(),
					onClose: vi.fn(),
				}),
			);
		});

		// Both assets are rendered with their select ("选用") button
		expect(document.body.textContent).toContain("我的背景图");
		expect(document.body.textContent).toContain("他人素材");
		const selectButtons = [...document.querySelectorAll("button")].filter(
			(btn) => (btn.textContent || "").replace(/\s+/g, "") === "选用",
		);
		expect(selectButtons).toHaveLength(2);

		// Only the manageable asset renders Edit & Delete buttons
		const editButtons = document.querySelectorAll('button[title="编辑名称与分类"]');
		const deleteButtons = document.querySelectorAll('button[title="删除素材"]');
		expect(editButtons).toHaveLength(1);
		expect(deleteButtons).toHaveLength(1);
	});
});
