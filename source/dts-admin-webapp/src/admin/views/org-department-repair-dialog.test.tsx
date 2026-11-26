// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { UserDepartmentResult, UserDepartmentRun } from "@/admin/types";
import OrgDepartmentRepairDialog from "./org-department-repair-dialog";

const api = vi.hoisted(() => ({
	getUserDepartmentRun: vi.fn<() => Promise<UserDepartmentRun | null>>(),
	startUserDepartmentCheck: vi.fn(),
	startUserDepartmentRepair: vi.fn(),
}));

vi.mock("@/admin/api/adminApi", () => ({ adminApi: api }));
vi.mock("antd", () => ({
	Alert: ({ message, action }: { message: ReactNode; action?: ReactNode }) => (
		<div role="alert">
			{message}
			{action}
		</div>
	),
	Button: ({ children, disabled, onClick }: { children: ReactNode; disabled?: boolean; onClick: () => void }) => (
		<button type="button" disabled={disabled} onClick={onClick}>
			{children}
		</button>
	),
	Input: () => null,
	Modal: ({ children }: { children: ReactNode }) => <div>{children}</div>,
	Progress: () => null,
	Select: () => null,
	Tag: () => null,
	Table: ({ dataSource }: { dataSource: UserDepartmentResult[] }) => (
		<div>
			{dataSource.map(({ username, fullName }) => (
				<p key={username}>{fullName}</p>
			))}
		</div>
	),
}));

const queryPrefix = ["admin", "orgs", "user-department-run"];
const onClose = vi.fn();
const onRepairComplete = vi.fn();

let host: HTMLDivElement;
let root: Root;
let client: QueryClient;

function check(runId: string, actor = "sysadmin", fullName = "测试人员"): UserDepartmentRun {
	return {
		runId,
		actor,
		mode: "CHECK",
		status: "DONE",
		startedAt: "2026-11-26T08:00:00Z",
		total: 1,
		processed: 1,
		outcomes: { NEEDS_REPAIR: 1 },
		issues: {},
		skipReasons: {},
		mdmDiffers: 0,
		items: [
			{ username: "tester", fullName, outcome: "NEEDS_REPAIR", issues: [], departmentGroups: [], mdmDiffers: false },
		],
	};
}

async function flushQueryUpdates() {
	await act(async () => {
		await vi.advanceTimersByTimeAsync(1);
	});
}

async function showFor(actor: string) {
	await act(async () => {
		root.render(
			<QueryClientProvider client={client}>
				<OrgDepartmentRepairDialog key={actor} actor={actor} onClose={onClose} onRepairComplete={onRepairComplete} />
			</QueryClientProvider>,
		);
	});
	await flushQueryUpdates();
}

async function reRead() {
	await act(async () => {
		await client.invalidateQueries({ queryKey: queryPrefix });
	});
	await flushQueryUpdates();
}

function button(label: string) {
	return Array.from(host.querySelectorAll("button")).find((item) => item.textContent === label);
}

async function click(label: string) {
	const target = button(label);
	expect(target?.disabled).toBe(false);
	await act(async () => target?.click());
}

beforeEach(() => {
	vi.useFakeTimers();
	vi.resetAllMocks();
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	host = document.createElement("div");
	document.body.append(host);
	root = createRoot(host);
	client = new QueryClient();
});

afterEach(async () => {
	await act(async () => root.unmount());
	client.clear();
	host.remove();
	vi.useRealTimers();
});

describe("人员部门修复确认", () => {
	it("只提交当前已确认的检查批次，批次变更后需要重新确认", async () => {
		api.getUserDepartmentRun.mockResolvedValue(check("check-1"));
		await showFor("sysadmin");
		await click("修复 1 人");
		expect(button("确认修复")).toBeDefined();

		api.getUserDepartmentRun.mockResolvedValue(check("check-2"));
		await reRead();
		expect(button("确认修复")).toBeUndefined();
		expect(api.startUserDepartmentRepair).not.toHaveBeenCalled();
		await click("修复 1 人");
		await click("确认修复");
		expect(api.startUserDepartmentRepair).toHaveBeenCalledExactlyOnceWith("check-2");
	});

	it("查询失败或切换账号时隐藏缓存中的人员并关闭修复确认", async () => {
		api.getUserDepartmentRun.mockResolvedValue(check("check-1"));
		await showFor("sysadmin");
		await click("修复 1 人");
		expect(host.textContent).toContain("测试人员");

		api.getUserDepartmentRun.mockRejectedValue(new Error("Forbidden"));
		await reRead();
		expect(host.textContent).toContain("暂时无法读取检查或修复结果");
		expect(host.textContent).not.toContain("测试人员");
		expect(button("确认修复")).toBeUndefined();
		expect(button("导出清单")?.disabled).toBe(true);

		api.getUserDepartmentRun.mockResolvedValue(check("check-1"));
		await showFor("other-sysadmin");
		expect(host.textContent).not.toContain("测试人员");
		expect(button("修复")?.disabled).toBe(true);
		expect(api.startUserDepartmentRepair).not.toHaveBeenCalled();
	});
});
