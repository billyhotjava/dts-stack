// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { MenuTree } from "#/entity";
import { PermissionType } from "#/enum";
import { useMenuStore } from "@/store/menuStore";
import useUserStore from "@/store/userStore";

const mocks = vi.hoisted(() => ({
	push: vi.fn(),
	todos: vi.fn(),
	apiGet: vi.fn(),
	apiPost: vi.fn(),
	apiPut: vi.fn(),
	actionRenderers: [] as Array<(record: any) => any[]>,
}));
vi.mock("@/routes/hooks", () => ({ useRouter: () => ({ push: mocks.push }) }));
vi.mock("@/api/services/workbenchService", () => ({ default: { todos: mocks.todos } }));
vi.mock("@/api/apiClient", () => ({
	default: {
		get: mocks.apiGet,
		post: mocks.apiPost,
		put: mocks.apiPut,
	},
}));
vi.mock("./components/RequirementFeedbackPanel", () => ({
	default: () => <div data-testid="requirement-feedback-panel-stub">用户需求反馈面板</div>,
}));
vi.mock("antd", () => ({
	Alert: ({ message, action }: { message: ReactNode; action?: ReactNode }) => (
		<div role="alert">
			{message}
			{action}
		</div>
	),
	Button: ({
		children,
		onClick,
		disabled,
		...rest
	}: {
		children: ReactNode;
		onClick?: () => void;
		disabled?: boolean;
		[key: string]: unknown;
	}) => (
		<button type="button" onClick={onClick} disabled={disabled} data-testid={rest["data-testid"] as string | undefined}>
			{children}
		</button>
	),
	Card: ({
		children,
		extra,
		...rest
	}: {
		children: ReactNode;
		extra?: ReactNode;
		[key: string]: unknown;
	}) => (
		<div data-testid={rest["data-testid"] as string | undefined}>
			{extra}
			{children}
		</div>
	),
	Input: ({
		value,
		onChange,
		placeholder,
	}: {
		value?: string;
		onChange?: (event: { target: { value: string } }) => void;
		placeholder?: string;
	}) => <input value={value ?? ""} placeholder={placeholder} onChange={onChange} />,
	Modal: ({
		open,
		children,
		onOk,
		onCancel,
		okText,
	}: {
		open?: boolean;
		children?: ReactNode;
		onOk?: () => void;
		onCancel?: () => void;
		okText?: string;
	}) =>
		open ? (
			<div data-testid="mock-modal">
				{children}
				<button type="button" onClick={onOk}>
					{okText || "确定"}
				</button>
				<button type="button" onClick={onCancel}>
					取消
				</button>
			</div>
		) : null,
	Space: ({ children }: { children: ReactNode }) => <div>{children}</div>,
	Tag: ({ children }: { children: ReactNode }) => <span>{children}</span>,
	Typography: {
		Text: ({ children }: { children: ReactNode }) => <span>{children}</span>,
	},
	Select: () => null,
}));
vi.mock("@/components/console-page", () => ({ PlatformSummaryCards: () => null }));
vi.mock("@/components/empty-state", () => ({ EmptyState: ({ title }: { title: string }) => <p>{title}</p> }));
vi.mock("@/components/table", () => ({
	actionColumn: (factory: (record: any) => any[]) => {
		mocks.actionRenderers.push(factory);
		return { key: "actions", __factory: factory };
	},
	CompactTable: ({ dataSource = [], columns = [] }: { dataSource?: any[]; columns?: any[] }) => {
		const actionCol = columns.find((col) => col && col.key === "actions" && typeof col.__factory === "function");
		const statusCol = columns.find((col) => col && col.dataIndex === "status" && typeof col.render === "function");
		return (
			<div data-testid="mock-table">
				{dataSource.map((record, index) => (
					<div key={record.id || record.externalTaskId || index}>
						<span>{record.title}</span>
						{statusCol ? <span>{statusCol.render(record.status, record)}</span> : null}
						{actionCol
							? actionCol
									.__factory(record)
									.filter((item: any) => !item.hidden)
									.map((item: any) => (
										<button key={item.key} type="button" onClick={item.onClick} disabled={item.disabled}>
											{item.label}
										</button>
									))
							: null}
					</div>
				))}
			</div>
		);
	},
}));

import Page from "./WorkflowCenterPage";

const menu = (path: string) =>
	({ id: path, name: path, path, type: PermissionType.MENU, children: [] }) as unknown as MenuTree;
let container: HTMLDivElement;
let root: Root;
const flush = () => act(async () => undefined);
const renderPage = () => {
	const queryClient = new QueryClient();
	return act(async () =>
		root.render(
			<QueryClientProvider client={queryClient}>
				<Page />
			</QueryClientProvider>,
		),
	);
};
beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	mocks.todos.mockResolvedValue([]);
	mocks.apiGet.mockResolvedValue([]);
	mocks.apiPost.mockResolvedValue({ ok: true });
	mocks.apiPut.mockResolvedValue({});
	mocks.actionRenderers.length = 0;
	useUserStore.setState({ userInfo: {}, userToken: {} });
	useMenuStore.getState().setMenus([menu("/workbench/todo")]);
});
afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	useMenuStore.getState().clearMenus();
	useUserStore.setState({ userInfo: {}, userToken: {} });
	vi.clearAllMocks();
});
const button = (text: string) =>
	[...container.querySelectorAll("button")].find((item) => item.textContent?.trim() === text);

it("does not expose approval or quality shortcuts without their menu grants", async () => {
	await renderPage();
	await flush();
	expect(button("审批入口")).toBeUndefined();
	expect(button("质量规则")).toBeUndefined();
	expect(mocks.apiGet).not.toHaveBeenCalledWith(expect.objectContaining({ url: "/master-data/business-domains/approvals" }));
	expect(mocks.push).not.toHaveBeenCalled();
});
it("updates shortcut visibility when the granted menus change", async () => {
	await renderPage();
	await flush();
	await act(async () =>
		useMenuStore
			.getState()
			.setMenus([
				menu("/workbench/todo"),
				menu("/security/dataset-access-approval"),
				menu("/governance/rules/catalog"),
			]),
	);
	expect(button("审批入口")).toBeDefined();
	expect(button("质量规则")).toBeDefined();
	await act(async () => button("审批入口")!.click());
	expect(mocks.push).toHaveBeenCalledWith("/security/dataset-access-approval");
	await act(async () => useMenuStore.getState().setMenus([menu("/workbench/todo")]));
	expect(button("审批入口")).toBeUndefined();
	expect(button("质量规则")).toBeUndefined();
});

it("renders safe SSO external links and hides disabled or unsafe URLs", async () => {
	mocks.apiGet.mockImplementation(async (cfg: { url: string }) => {
		if (cfg.url === "/infra/external-links") {
			return [
				{ entryKey: "oa", name: "协同办公 OA", url: "https://oa.example.local/sso", enabled: true },
				{ entryKey: "disabled", name: "停用系统", url: "https://disabled.example.local", enabled: false },
				{ entryKey: "xss", name: "非法脚本", url: "javascript:alert(1)", enabled: true },
			];
		}
		return [];
	});
	const openSpy = vi.spyOn(window, "open").mockImplementation(() => null);
	try {
		await renderPage();
		await flush();
		expect(container.textContent).toContain("协同办公 OA");
		expect(container.textContent).not.toContain("停用系统");
		expect(container.textContent).not.toContain("非法脚本");
		await act(async () => button("协同办公 OA")!.click());
		expect(openSpy).toHaveBeenCalledWith("https://oa.example.local/sso", "_blank", "noopener,noreferrer");
		expect(mocks.apiPost).toHaveBeenCalledWith(
			expect.objectContaining({ url: "/infra/external-links/oa/visit" }),
		);
	} finally {
		openSpy.mockRestore();
	}
});

it("switches to the embedded requirement feedback panel and lets admin manage external todos", async () => {
	useUserStore.getState().actions.setUserInfo({ username: "opadmin", roles: ["ROLE_OP_ADMIN"] } as any);
	mocks.todos.mockResolvedValue([
		{
			id: "ext-1",
			type: "EXTERNAL_TODO",
			sourceSystem: "OA",
			externalTaskId: "OA-100",
			title: "[OA] 审批单据",
			status: "OPEN",
			externalUrl: "https://oa.example.local/task/100",
		},
	]);
	mocks.apiGet.mockImplementation(async (cfg: { url: string }) => {
		if (cfg.url === "/internal/workbench/external-todos") {
			return [
				{
					id: "ext-1",
					sourceSystem: "OA",
					externalTaskId: "OA-100",
					title: "审批单据",
					assigneeLogin: "zhangsan",
					assigneeDept: "D01",
					status: "OPEN",
					externalUrl: "https://oa.example.local/task/100",
				},
			];
		}
		return [];
	});

	await renderPage();
	await flush();

	expect(button("登记外部待办")).toBeDefined();
	expect(button("标记已办")).toBeDefined();
	expect(button("忽略")).toBeDefined();

	await act(async () => button("标记已办")!.click());
	await flush();
	expect(mocks.apiPut).toHaveBeenCalledWith({
		url: "/internal/workbench/external-todos",
		data: expect.objectContaining({
			sourceSystem: "OA",
			externalTaskId: "OA-100",
			title: "审批单据",
			assigneeLogin: "zhangsan",
			status: "DONE",
		}),
	});

	await act(async () => button("用户需求反馈")!.click());
	await flush();
	expect(container.querySelector('[data-testid="requirement-feedback-panel-stub"]')).not.toBeNull();
});

it("renders LIFECYCLE_APPROVAL todos with SECOND_APPROVAL_PENDING label and navigates to approval route", async () => {
	mocks.todos.mockResolvedValue([
		{
			id: "lc-2",
			type: "LIFECYCLE_APPROVAL",
			title: "生命周期审批：d2_finance (PERMANENT_DESTROY)",
			status: "SECOND_APPROVAL_PENDING",
			route: "/catalog/assets",
		},
	]);

	await renderPage();
	await flush();

	expect(container.textContent).toContain("生命周期审批：d2_finance (PERMANENT_DESTROY)");
	expect(container.textContent).toContain("待二次审批");
	const approveBtn = button("前往审批");
	expect(approveBtn).toBeDefined();
	await act(async () => approveBtn!.click());
	expect(mocks.push).toHaveBeenCalledWith("/catalog/assets");
});

it("routes QUALITY and QUALITY_ISSUE todos via record.route even without catalog menu grant", async () => {
	mocks.todos.mockResolvedValue([
		{
			id: "run-99",
			type: "QUALITY",
			title: "订单号非空检查",
			status: "FAILED",
			route: "/governance/rules/runs/run-99",
		},
		{
			id: "issue-1",
			type: "QUALITY_ISSUE",
			title: "修复订单号空值",
			status: "OPEN",
			route: "/governance/rules/runs/run-99?issueId=issue-1",
		},
	]);

	await renderPage();
	await flush();

	const viewQualityBtn = button("查看质量");
	expect(viewQualityBtn).toBeDefined();
	await act(async () => viewQualityBtn!.click());
	expect(mocks.push).toHaveBeenCalledWith("/governance/rules/runs/run-99");

	const handleIssueBtn = button("前往处理");
	expect(handleIssueBtn).toBeDefined();
	await act(async () => handleIssueBtn!.click());
	expect(mocks.push).toHaveBeenCalledWith("/governance/rules/runs/run-99?issueId=issue-1");
});

const approvalMenu = "/governance/master-data/approvals";
const approvalApi = "/master-data/business-domains/approvals";

it("loads only pending built-in MDM approvals and opens the existing approval page", async () => {
	useMenuStore.getState().setMenus([menu("/workbench/todo"), menu(approvalMenu)]);
	const item = { objectName: "供应商档案", domainName: "采购域", version: 1, status: "PENDING", provider: "BUILTIN" };
	mocks.apiGet.mockImplementation(async ({ url }: { url: string }) =>
		url === approvalApi
			? [
					{ ...item, id: "built-in", businessKey: "S-001", subjectType: "RECORD" },
					{ ...item, id: "external", objectName: "外部审批对象", provider: "EXTERNAL" },
					{ ...item, id: "completed", objectName: "已完成审批对象", status: "APPROVED" },
				]
			: [],
	);
	await renderPage();
	await vi.waitFor(() => expect(container.textContent).toContain("供应商档案 · S-001 · V1"));
	expect(container.textContent).not.toContain("外部审批对象");
	expect(container.textContent).not.toContain("已完成审批对象");
	expect(mocks.apiGet).toHaveBeenCalledWith(
		expect.objectContaining({ url: approvalApi, params: { scope: "review", provider: "BUILTIN" } }),
	);
	await act(async () => button("前往审批")!.click());
	expect(mocks.push).toHaveBeenCalledWith(approvalMenu);
	await act(async () => useMenuStore.getState().setMenus([menu("/workbench/todo")]));
	expect(container.textContent).not.toContain("供应商档案");
});

it("shows normal empty state when the MDM source has no pending approvals", async () => {
	useMenuStore.getState().setMenus([menu("/workbench/todo"), menu(approvalMenu)]);
	await renderPage();
	await vi.waitFor(() => expect(container.textContent).toContain("暂无待办"));
	expect(container.querySelector('[role="alert"]')).toBeNull();
});

it("keeps other todos visible on an MDM failure and lets the source retry", async () => {
	useMenuStore.getState().setMenus([menu("/workbench/todo"), menu(approvalMenu)]);
	mocks.todos.mockResolvedValue([{ id: "quality-1", type: "QUALITY_ISSUE", title: "订单非空检查" }]);
	let fail = true;
	mocks.apiGet.mockImplementation(async ({ url }: { url: string }) => {
		if (fail && url === approvalApi) throw new Error("service unavailable");
		return [];
	});
	await renderPage();
	await vi.waitFor(() => expect(container.textContent).toContain("主数据审批待办加载失败"));
	expect(container.textContent).toContain("订单非空检查");
	fail = false;
	await act(async () => button("重试")!.click());
	await vi.waitFor(() => expect(container.querySelector('[role="alert"]')).toBeNull());
	expect(container.textContent).toContain("订单非空检查");
	expect(mocks.todos).toHaveBeenCalledTimes(1);
});
