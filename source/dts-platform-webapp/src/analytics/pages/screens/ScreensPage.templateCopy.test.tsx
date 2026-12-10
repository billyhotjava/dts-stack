// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ScreenTemplateItem } from "../../api/analyticsApi";
import ScreensPage from "./ScreensPage";

const { api, navigateMock, toastErrorMock } = vi.hoisted(() => ({
	api: {
		listScreens: vi.fn(),
		listScreenTemplates: vi.fn(),
		getCurrentUser: vi.fn(),
		createScreenFromTemplate: vi.fn(),
	},
	navigateMock: vi.fn(),
	toastErrorMock: vi.fn(),
}));

vi.mock("../../api/analyticsApi", () => ({ analyticsApi: api }));
vi.mock("@/api/platformApi", () => ({ getDomainTree: vi.fn(async () => []) }));
vi.mock("@/store/userStore", () => ({ useUserInfo: () => ({}), useUserRoles: () => [] }));
vi.mock("react-router", () => ({ useNavigate: () => navigateMock }));
vi.mock("sonner", () => ({
	toast: {
		error: toastErrorMock,
		success: vi.fn(),
	},
}));
vi.mock("antd", () => ({
	Button: ({ children }: { children?: ReactNode }) => children,
	Dropdown: ({ children }: { children?: ReactNode }) => children,
	Input: () => null,
	message: { error: vi.fn(), success: vi.fn(), info: vi.fn(), warning: vi.fn() },
	Modal: Object.assign(() => null, { confirm: vi.fn() }),
	Select: Object.assign(() => null, { Option: () => null }),
	Spin: ({ children }: { children?: ReactNode }) => children,
	Tree: () => null,
}));
vi.mock("@/components/table", () => ({
	actionColumn: () => ({}),
	CompactTable: () => <div data-testid="screens-table" />,
}));
vi.mock("./components", () => ({
	ScreenAclPanel: () => null,
	TemplateGallery: ({ onClose }: { onClose: () => void }) => (
		<div data-testid="template-gallery">
			<button type="button" onClick={onClose}>
				关闭模板库
			</button>
		</div>
	),
}));
vi.mock("./components/ScreenResourceLibraryPanel", () => ({
	ScreenResourceLibraryPanel: ({
		onUseTemplate,
	}: {
		mode: string;
		onUseTemplate?: (tpl: ScreenTemplateItem) => void;
	}) => (
		<div data-testid="resource-library">
			<button
				type="button"
				data-testid="use-template-btn"
				onClick={() =>
					onUseTemplate?.({
						id: 77,
						name: "经营总览模板",
						category: "custom",
						listed: true,
					})
				}
			>
				一键复制创建
			</button>
		</div>
	),
}));
vi.mock("./components/ClassificationTag", () => ({ ClassificationTag: () => null }));
vi.mock("./components/CreateScreenIntakeModal", () => ({
	CreateScreenIntakeModal: ({
		open,
		mode,
		title,
		defaultName,
		okText,
		onCancel,
		onSubmit,
	}: {
		open: boolean;
		mode?: string;
		title?: string;
		defaultName?: string;
		okText?: string;
		onCancel: () => void;
		onSubmit: (payload: {
			name: string;
			classification: "PUBLIC" | "INTERNAL" | "SECRET" | "CONFIDENTIAL";
			domainId?: string;
		}) => void | Promise<void>;
	}) =>
		open && mode === "create" ? (
			<div data-testid="create-intake-modal" data-title={title} data-default-name={defaultName} data-ok-text={okText}>
				<button
					type="button"
					data-testid="submit-intake-btn"
					onClick={() =>
						void onSubmit({
							name: defaultName || "自定义大屏",
							classification: "SECRET",
							domainId: "domain-1",
						})
					}
				>
					提交
				</button>
				<button type="button" data-testid="cancel-intake-btn" onClick={onCancel}>
					取消
				</button>
			</div>
		) : null,
}));
vi.mock("./components/ImportPreviewModal", () => ({ ImportPreviewModal: () => null }));
vi.mock("./components/ScreenListPreview", () => ({
	ScreenListPreview: ({ children }: { children?: ReactNode }) => children,
	ScreenPreviewName: () => null,
}));
vi.mock("./components/ScreenBatchGrantModal", () => ({ ScreenBatchGrantModal: () => null }));
vi.mock("./components/UnclassifiedScreensModal", () => ({ UnclassifiedScreensModal: () => null }));

Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });

beforeEach(() => {
	api.listScreens.mockReset().mockResolvedValue([]);
	api.listScreenTemplates.mockReset().mockResolvedValue([]);
	api.getCurrentUser.mockReset().mockResolvedValue({ id: 1, is_superuser: true });
	api.createScreenFromTemplate.mockReset();
	navigateMock.mockReset();
	toastErrorMock.mockReset();
	window.localStorage.clear();
});

afterEach(() => {
	vi.restoreAllMocks();
	document.body.innerHTML = "";
});

async function renderPage() {
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	await act(async () => root.render(<ScreensPage />));
	return { host, root };
}

function findButton(host: HTMLElement, text: string): HTMLButtonElement {
	const btn = [...host.querySelectorAll("button")].find((b) => b.textContent?.includes(text));
	if (!btn) throw new Error(`Button not found: ${text}`);
	return btn as HTMLButtonElement;
}

it("one-click template copy prefills copy name, bypasses TemplateGallery, and navigates to editor", async () => {
	api.createScreenFromTemplate.mockResolvedValueOnce({ id: 901, name: "经营总览模板 - 副本" });
	const { host, root } = await renderPage();
	try {
		await act(async () => findButton(host, "模板资源库").click());
		await act(async () => {
			(host.querySelector('[data-testid="use-template-btn"]') as HTMLButtonElement).click();
		});

		const modal = host.querySelector('[data-testid="create-intake-modal"]');
		expect(modal).not.toBeNull();
		expect(modal?.getAttribute("data-default-name")).toBe("经营总览模板 - 副本");
		expect(modal?.getAttribute("data-title")).toBe("从模板复制创建");
		expect(modal?.getAttribute("data-ok-text")).toBe("创建大屏");

		await act(async () => {
			(host.querySelector('[data-testid="submit-intake-btn"]') as HTMLButtonElement).click();
		});

		expect(host.querySelector('[data-testid="template-gallery"]')).toBeNull();
		expect(api.createScreenFromTemplate).toHaveBeenCalledWith(77, {
			name: "经营总览模板 - 副本",
			classification: "SECRET",
			domainId: "domain-1",
		});
		expect(navigateMock).toHaveBeenCalledWith("/bi/screens/901/edit");
	} finally {
		await act(async () => root.unmount());
	}
});

it("shows error toast without navigating to /bi/screens/new when template instantiation fails", async () => {
	api.createScreenFromTemplate.mockRejectedValueOnce(new Error("模板服务异常"));
	const { host, root } = await renderPage();
	try {
		await act(async () => findButton(host, "模板资源库").click());
		await act(async () => {
			(host.querySelector('[data-testid="use-template-btn"]') as HTMLButtonElement).click();
		});
		await act(async () => {
			(host.querySelector('[data-testid="submit-intake-btn"]') as HTMLButtonElement).click();
		});

		expect(toastErrorMock).toHaveBeenCalledWith("模板服务异常");
		expect(navigateMock).not.toHaveBeenCalled();
		expect(host.querySelector('[data-testid="create-intake-modal"]')).not.toBeNull();
	} finally {
		await act(async () => root.unmount());
	}
});

it("clears pendingTemplate and defaultName on cancel so 新建大屏 opens TemplateGallery cleanly", async () => {
	const { host, root } = await renderPage();
	try {
		await act(async () => findButton(host, "模板资源库").click());
		await act(async () => {
			(host.querySelector('[data-testid="use-template-btn"]') as HTMLButtonElement).click();
		});
		await act(async () => {
			(host.querySelector('[data-testid="cancel-intake-btn"]') as HTMLButtonElement).click();
		});
		expect(host.querySelector('[data-testid="create-intake-modal"]')).toBeNull();

		await act(async () => findButton(host, "新建大屏").click());
		const modal = host.querySelector('[data-testid="create-intake-modal"]');
		expect(modal?.getAttribute("data-default-name")).toBe("");
		expect(modal?.getAttribute("data-title")).toBe("新建大屏");
		expect(modal?.getAttribute("data-ok-text")).toBe("下一步");

		await act(async () => {
			(host.querySelector('[data-testid="submit-intake-btn"]') as HTMLButtonElement).click();
		});
		expect(api.createScreenFromTemplate).not.toHaveBeenCalled();
		expect(host.querySelector('[data-testid="template-gallery"]')).not.toBeNull();
	} finally {
		await act(async () => root.unmount());
	}
});
