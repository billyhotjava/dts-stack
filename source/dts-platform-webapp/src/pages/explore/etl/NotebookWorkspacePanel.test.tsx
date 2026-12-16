// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import * as notebookApi from "@/api/notebook-workspace";
import NotebookWorkspacePanel from "@/pages/explore/etl/NotebookWorkspacePanel";

vi.mock("@/api/notebook-workspace", () => ({
	listNotebookNodes: vi.fn(),
	listNotebookProfiles: vi.fn(),
	listMyNotebookSessions: vi.fn(),
	startNotebookSession: vi.fn(),
	switchNotebookNode: vi.fn(),
	stopNotebookSession: vi.fn(),
	archiveNotebookSession: vi.fn(),
}));

const sampleNodes: notebookApi.ComputeNodePublic[] = [
	{
		id: "node-1",
		nodeCode: "hygon-train-01",
		displayName: "海光训练节点-1",
		nodeRole: "DCU_TRAINING",
		dataDomain: "DESIGN",
		arch: "x86_64",
		cpuModel: "Hygon 7491",
		cpuCoresTotal: 128,
		memoryTotalGb: 768,
		dcuModel: "BW100-E5x16",
		healthStatus: "ONLINE",
		schedulable: true,
		totalDcuCount: 8,
		healthyDcuCount: 8,
		allocatedDcuCount: 2,
		freeDcuCount: 6,
		activeSessionCount: 1,
		metricsStale: false,
	},
];

const sampleProfiles: notebookApi.NotebookProfile[] = [
	{
		id: "prof-cpu",
		profileCode: "cpu-lite",
		displayName: "轻量数据分析 (CPU)",
		category: "CPU_LITE",
		imageRef: "dts-jupyter-cpu:1.0.0",
		cpuLimit: 4,
		memoryLimitGb: 16,
		shmSizeGb: 8,
		dcuCount: 0,
		debugCapabilities: false,
		idleTimeoutMinutes: 120,
		enabled: true,
		sortOrder: 10,
	},
];

const runningSession: notebookApi.NotebookSession = {
	id: "sess-1",
	username: "alice",
	serverName: "dts-s1",
	nodeId: "node-1",
	nodeCode: "hygon-train-01",
	nodeDisplayName: "海光训练节点-1",
	profileId: "prof-cpu",
	profileCode: "cpu-lite",
	profileDisplayName: "轻量数据分析 (CPU)",
	dcuCount: 0,
	dcuIndices: [],
	viewMode: "LAB",
	status: "RUNNING",
	hubUrl: "/jupyter/user/alice/dts-s1",
	labUrl: "/jupyter/user/alice/dts-s1/lab",
	notebookUrl: "/jupyter/user/alice/dts-s1/tree",
};

describe("NotebookWorkspacePanel", () => {
	let container: HTMLDivElement;
	let root: Root;

	beforeEach(() => {
		(globalThis as any).IS_REACT_ACT_ENVIRONMENT = true;
		if (!window.matchMedia) {
			window.matchMedia = () =>
				({
					matches: false,
					media: "",
					onchange: null,
					addListener: () => {},
					removeListener: () => {},
					addEventListener: () => {},
					removeEventListener: () => {},
					dispatchEvent: () => false,
				}) as MediaQueryList;
		}
		container = document.createElement("div");
		document.body.appendChild(container);
		root = createRoot(container);
		vi.clearAllMocks();
		vi.mocked(notebookApi.listNotebookNodes).mockResolvedValue(sampleNodes);
		vi.mocked(notebookApi.listNotebookProfiles).mockResolvedValue(sampleProfiles);
	});

	afterEach(async () => {
		await act(async () => {
			root.unmount();
		});
		container.remove();
	});

	it("renders available Hygon node summary and starts a running Lab/Notebook session", async () => {
		vi.mocked(notebookApi.listMyNotebookSessions).mockResolvedValue([]);
		vi.mocked(notebookApi.startNotebookSession).mockImplementation(async () => {
			vi.mocked(notebookApi.listMyNotebookSessions).mockResolvedValue([runningSession]);
			return runningSession;
		});

		await act(async () => {
			root.render(<NotebookWorkspacePanel />);
		});
		await act(async () => {
			await Promise.resolve();
		});

		expect(container.textContent).toContain("海光训练节点-1");
		expect(container.textContent).toContain("空闲 6 / 8 卡");

		const startBtn = container.querySelector('[data-testid="notebook-start-btn"]') as HTMLButtonElement;
		expect(startBtn).toBeTruthy();

		await act(async () => {
			startBtn.click();
			await Promise.resolve();
		});
		await act(async () => {
			await Promise.resolve();
		});

		expect(notebookApi.startNotebookSession).toHaveBeenCalledTimes(1);
		const iframe = container.querySelector('[data-testid="notebook-workspace-iframe"]') as HTMLIFrameElement;
		expect(iframe).toBeTruthy();
		expect(iframe.src).toContain("/jupyter/user/alice/dts-s1/lab");
	});

	it("keeps the original workspace accessible while a node switch is pending", async () => {
		vi.mocked(notebookApi.listMyNotebookSessions).mockResolvedValue([
			{
				...runningSession,
				id: "sess-2",
				status: "STARTING",
				switchFromSessionId: runningSession.id,
				nodeDisplayName: "新节点",
				labUrl: "/pending/lab",
			},
			runningSession,
		]);
		await act(async () => {
			root.render(<NotebookWorkspacePanel />);
		});
		expect(container.textContent).toContain("正在准备目标节点 新节点");
		expect(container.querySelector("iframe")?.getAttribute("src")).toBe(runningSession.labUrl);
		expect(container.querySelector<HTMLButtonElement>('[data-testid="notebook-switch-btn"]')?.disabled).toBe(true);
	});

	it("shows visible runtime stage and static layout preview when no session is running", async () => {
		vi.mocked(notebookApi.listNotebookNodes).mockResolvedValue([]);
		vi.mocked(notebookApi.listMyNotebookSessions).mockResolvedValue([]);

		await act(async () => {
			root.render(<NotebookWorkspacePanel />);
		});
		await act(async () => {
			await Promise.resolve();
		});

		expect(container.querySelector('[data-testid="notebook-ready-workbench"]')).toBeTruthy();
		expect(container.textContent).toContain("开启真实运行界面需完成 3 项前置准备");

		const previewBtn = container.querySelector('[data-testid="notebook-open-preview-btn"]') as HTMLButtonElement;
		expect(previewBtn).toBeTruthy();
		await act(async () => {
			previewBtn.click();
		});

		expect(container.querySelector('[data-testid="notebook-layout-preview"]')).toBeTruthy();
		expect(container.textContent).toContain("静态界面预览（示例数据，非真实 Jupyter 内核执行）");
	});

	it("surfaces backend load error explicitly instead of rendering a silent blank panel", async () => {
		vi.mocked(notebookApi.listNotebookNodes).mockRejectedValue(new Error("HTTP 404 Not Found"));
		vi.mocked(notebookApi.listMyNotebookSessions).mockResolvedValue([]);

		await act(async () => {
			root.render(<NotebookWorkspacePanel />);
		});
		await act(async () => {
			await Promise.resolve();
		});

		expect(container.textContent).toContain("交互式工作台后端接口未就绪或请求失败");
		expect(container.textContent).toContain("HTTP 404 Not Found");
	});
});
