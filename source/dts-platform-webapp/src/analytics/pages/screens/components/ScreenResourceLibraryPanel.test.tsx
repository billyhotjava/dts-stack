// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ScreenTemplateItem } from "../../../api/analyticsApi";
import { ScreenResourceLibraryPanel } from "./ScreenResourceLibraryPanel";

const { api, messageMock } = vi.hoisted(() => ({
	api: {
		listScreenTemplates: vi.fn(),
		getCurrentUser: vi.fn(),
		updateScreenTemplateListing: vi.fn(),
		deleteScreenTemplate: vi.fn(),
	},
	messageMock: {
		success: vi.fn(),
		error: vi.fn(),
		info: vi.fn(),
	},
}));

vi.mock("../../../api/analyticsApi", () => ({ analyticsApi: api }));
vi.mock("./ScreenImageLibraryModal", () => ({ ScreenImageAssetLibraryPanel: () => null }));
vi.mock("antd", () => ({
	Button: ({ children, onClick, danger }: { children?: ReactNode; onClick?: () => void; danger?: boolean }) => (
		<button type="button" data-danger={danger ? "true" : undefined} onClick={onClick}>
			{children}
		</button>
	),
	Card: ({ title, extra, children }: { title?: ReactNode; extra?: ReactNode; children?: ReactNode }) => (
		<div>
			<div>{title}</div>
			<div>{extra}</div>
			<div>{children}</div>
		</div>
	),
	Empty: ({ description }: { description?: ReactNode }) => <div>{description}</div>,
	Input: {
		Search: () => <input />,
	},
	Popconfirm: ({ children, onConfirm }: { children?: ReactNode; onConfirm?: () => void }) => (
		<div data-testid="popconfirm">
			{children}
			<button type="button" data-testid="popconfirm-confirm" onClick={() => onConfirm?.()}>
				确认删除
			</button>
		</div>
	),
	Space: ({ children }: { children?: ReactNode }) => <div>{children}</div>,
	Spin: ({ children }: { children?: ReactNode }) => <div>{children}</div>,
	Tag: ({ children }: { children?: ReactNode }) => <span data-testid="tag">{children}</span>,
	message: messageMock,
}));

Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });

beforeEach(() => {
	api.listScreenTemplates.mockReset();
	api.getCurrentUser.mockReset().mockResolvedValue({ id: 10, is_superuser: false });
	api.updateScreenTemplateListing.mockReset();
	api.deleteScreenTemplate.mockReset();
	messageMock.success.mockReset();
	messageMock.error.mockReset();
	messageMock.info.mockReset();
});

afterEach(() => {
	vi.restoreAllMocks();
	document.body.innerHTML = "";
});

it("renders pageCount/carouselEnabled/listed badges and toggles listing or deletes only when authorized", async () => {
	const templates: ScreenTemplateItem[] = [
		{
			id: 1,
			name: "自研多页轮播模板",
			category: "custom",
			listed: true,
			pageCount: 3,
			carouselEnabled: true,
			canManage: true,
			creatorId: 10,
		},
		{
			id: 2,
			name: "共享只读模板",
			category: "official",
			listed: false,
			pages: [{ id: "p1" }, { id: "p2" }],
			carouselConfig: { enabled: true },
			canManage: false,
			creatorId: 99,
		},
	];
	api.listScreenTemplates.mockResolvedValue(templates);
	api.updateScreenTemplateListing.mockResolvedValue({ id: 1, listed: false });
	api.deleteScreenTemplate.mockResolvedValue(undefined);

	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	await act(async () => root.render(<ScreenResourceLibraryPanel mode="templates" onUseTemplate={vi.fn()} />));

	try {
		expect(host.textContent).toContain("3 页");
		expect(host.textContent).toContain("2 页");
		expect(host.textContent).toContain("轮播");
		expect(host.textContent).toContain("已上架");
		expect(host.textContent).toContain("已下架");

		// Only template 1 (canManage: true) should have 下架 & 删除 buttons
		const unlistButtons = [...host.querySelectorAll("button")].filter((b) => b.textContent === "下架");
		const deleteButtons = [...host.querySelectorAll("button")].filter((b) => b.textContent === "删除");
		expect(unlistButtons).toHaveLength(1);
		expect(deleteButtons).toHaveLength(1);

		await act(async () => {
			unlistButtons[0].click();
		});
		expect(api.updateScreenTemplateListing).toHaveBeenCalledWith(1, false);
		expect(messageMock.success).toHaveBeenCalledWith("模板已下架");

		// After delisting, button label should flip to 上架
		const listButtons = [...host.querySelectorAll("button")].filter((b) => b.textContent === "上架");
		expect(listButtons).toHaveLength(1);

		await act(async () => {
			(host.querySelector('[data-testid="popconfirm-confirm"]') as HTMLButtonElement).click();
		});
		expect(api.deleteScreenTemplate).toHaveBeenCalledWith(1);
		expect(host.textContent).not.toContain("自研多页轮播模板");
		expect(host.textContent).toContain("共享只读模板");
	} finally {
		await act(async () => root.unmount());
	}
});
