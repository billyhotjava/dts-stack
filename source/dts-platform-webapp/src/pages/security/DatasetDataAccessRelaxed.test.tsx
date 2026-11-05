// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { DatasetAccessRequestDialog } from "@/components/security/DatasetAccessRequestDialog";
import DatasetAccessApprovalPage from "./DatasetAccessApprovalPage";

const api = vi.hoisted(() => ({
	policy: vi.fn(),
	requests: vi.fn(),
	pending: vi.fn(),
	done: vi.fn(),
	create: vi.fn(),
	workflow: vi.fn(),
	users: vi.fn(),
	decide: vi.fn(),
	batch: vi.fn(),
}));
vi.mock("@/api/governanceControlPolicyApi", () => ({ getGovernanceControlPolicy: api.policy }));
vi.mock("@/api/platformApi", () => ({
	listMyDatasetAccessRequests: api.requests,
	listPendingDatasetAccessTasks: api.pending,
	listDoneDatasetAccessTasks: api.done,
	createDatasetAccessRequest: api.create,
	getDatasetAccessWorkflowPreview: api.workflow,
	decideDatasetAccessTask: api.decide,
	decideDatasetAccessTaskBatch: api.batch,
	cancelDatasetAccessRequest: vi.fn(),
	getCatalogAssetV2: vi.fn(),
	getDatasetAccessRequestDetail: vi.fn(),
}));
vi.mock("@/api/services/userDirectoryService", () => ({ default: { searchUsers: api.users } }));
vi.mock("@/store/userStore", () => ({
	useUserInfo: () => ({ username: "actor", roles: ["ROLE_OP_ADMIN"] }),
}));
vi.mock("@/hooks/useModuleManageAccess", () => ({ useCatalogManageAccess: () => true }));
vi.mock("@/routes/hooks", () => ({ useRouter: () => ({ push: vi.fn() }) }));
vi.mock("react-router", () => ({ useSearchParams: () => [new URLSearchParams(), vi.fn()] }));
vi.mock("@/components/page-header", () => ({
	PageHeader: ({ title, actions }: { title: string; actions?: ReactNode }) => (
		<header>
			<h1>{title}</h1>
			{actions}
		</header>
	),
}));
vi.mock("@/components/table", () => ({ actionColumn: () => ({}), CompactTable: () => <div /> }));
vi.mock("sonner", () => ({ toast: { success: vi.fn(), error: vi.fn(), warning: vi.fn() } }));
vi.mock("antd", () => {
	const Box = ({ children }: { children?: ReactNode }) => <div>{children}</div>;
	const Input = Object.assign((props: any) => <input value={props.value || ""} onChange={props.onChange} />, {
		TextArea: (props: any) => <textarea value={props.value || ""} onChange={props.onChange} />,
	});
	return {
		Alert: ({ message, description, action }: any) => (
			<section role="alert">
				{message}
				{description}
				{action}
			</section>
		),
		Button: ({ children, onClick, disabled }: any) => (
			<button type="button" onClick={onClick} disabled={disabled}>
				{children}
			</button>
		),
		Card: ({ title, children }: any) => (
			<section>
				{title}
				{children}
			</section>
		),
		Descriptions: Object.assign(Box, { Item: Box }),
		Drawer: ({ open, children }: any) => (open ? <aside>{children}</aside> : null),
		Input,
		Modal: ({ open, children }: any) => (open ? <div>{children}</div> : null),
		Select: () => <select />,
		Space: Box,
		Tag: Box,
		Typography: { Text: Box },
		Tabs: ({ items }: any) => (
			<div>
				{items.map((item: any) => (
					<section key={item.key}>
						{item.label}
						{item.children}
					</section>
				))}
			</div>
		),
	};
});
vi.mock("@/ui/dialog", () => ({
	Dialog: ({ open, children }: any) => (open ? <section role="dialog">{children}</section> : null),
	DialogContent: ({ children }: any) => <div>{children}</div>,
	DialogHeader: ({ children }: any) => <header>{children}</header>,
	DialogTitle: ({ children }: any) => <h2>{children}</h2>,
	DialogFooter: ({ children }: any) => <footer>{children}</footer>,
}));
vi.mock("@/ui/label", () => ({ Label: ({ children }: any) => <span>{children}</span> }));
vi.mock("@/ui/input", () => ({ Input: () => <input /> }));
vi.mock("@/ui/textarea", () => ({ Textarea: () => <textarea /> }));
vi.mock("@/ui/checkbox", () => ({ Checkbox: () => <input type="checkbox" /> }));
vi.mock("@/ui/popover", () => ({
	Popover: ({ children }: any) => <div>{children}</div>,
	PopoverContent: ({ children }: any) => <div>{children}</div>,
	PopoverTrigger: ({ children }: any) => <div>{children}</div>,
}));
vi.mock("@/ui/command", () => ({
	Command: ({ children }: any) => <div>{children}</div>,
	CommandEmpty: () => null,
	CommandGroup: ({ children }: any) => <div>{children}</div>,
	CommandInput: () => <input />,
	CommandItem: ({ children }: any) => <div>{children}</div>,
	CommandList: ({ children }: any) => <div>{children}</div>,
}));

let root: Root;
let container: HTMLDivElement;
const button = (name: string) =>
	Array.from(container.querySelectorAll("button")).find((item) => item.textContent === name);
async function render(node: ReactNode) {
	await act(async () => root.render(node));
}
const dialog = () => (
	<DatasetAccessRequestDialog
		open
		onOpenChange={vi.fn()}
		dataset={{ id: "dataset-a", name: "订单数据", ownerDept: "dept-a" }}
		defaultActions={["query"]}
	/>
);
beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	for (const mock of Object.values(api)) mock.mockReset();
	api.policy.mockResolvedValue({ relaxed: true });
	for (const mock of [api.requests, api.pending, api.done])
		mock.mockResolvedValue({ content: [], total: 0, page: 1, size: 10 });
	api.workflow.mockResolvedValue({ source: "DEFAULT", steps: [] });
	api.users.mockResolvedValue([]);
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
});
afterEach(() => {
	act(() => root.unmount());
	container.remove();
});

it("explains direct access and keeps history while removing relaxed-mode approval actions", async () => {
	await render(<DatasetAccessApprovalPage />);
	expect(container.textContent).toContain("无需逐人申请");
	expect(button("跨部门共享申请（暂未开放）")?.disabled).toBe(true);
	expect(container.textContent).not.toContain("待我审批");
	expect(container.textContent).not.toContain("批量批准");
	expect(api.requests).toHaveBeenCalled();
	expect(api.pending).not.toHaveBeenCalled();
});

it("turns the request dialog into an explanation without loading users or an approval chain", async () => {
	await render(dialog());
	expect(container.textContent).toContain("无需逐人申请");
	expect(button("跨部门共享申请（暂未开放）")?.disabled).toBe(true);
	expect(api.users).not.toHaveBeenCalled();
	expect(api.workflow).not.toHaveBeenCalled();
	expect(api.create).not.toHaveBeenCalled();
});

it("keeps history readable and writes unavailable when the current policy cannot be read, then allows retry", async () => {
	api.policy.mockRejectedValueOnce(new Error("策略暂不可读")).mockResolvedValue({ relaxed: true });
	await render(<DatasetAccessApprovalPage />);
	expect(container.textContent).toContain("访问策略读取失败");
	expect(api.requests).toHaveBeenCalled();
	expect(api.pending).not.toHaveBeenCalled();
	expect(api.decide).not.toHaveBeenCalled();
	await act(async () => button("重试")?.click());
	expect(api.policy).toHaveBeenCalledTimes(2);
	expect(container.textContent).toContain("无需逐人申请");
});

it("does not present a submit workflow while the request dialog policy failed", async () => {
	api.policy.mockRejectedValue(new Error("策略暂不可读"));
	await render(dialog());
	expect(container.textContent).toContain("访问策略读取失败");
	expect(api.users).not.toHaveBeenCalled();
	expect(api.workflow).not.toHaveBeenCalled();
	expect(api.create).not.toHaveBeenCalled();
});

it("keeps the original approval workbench available when relaxed mode is explicitly off", async () => {
	api.policy.mockResolvedValue({ relaxed: false });
	await render(<DatasetAccessApprovalPage />);
	expect(container.textContent).toContain("待我审批");
	expect(api.pending).toHaveBeenCalled();
});
