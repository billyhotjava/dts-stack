// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import ComputeNodeManagementView from "@/admin/views/compute-node-management";
import { adminApi } from "@/admin/api/adminApi";

vi.mock("@/admin/api/adminApi", () => ({
	adminApi: {
		listComputeNodes: vi.fn(),
		listNotebookProfiles: vi.fn(),
		listNotebookSessions: vi.fn(),
		listNotebookOrphans: vi.fn(),
		getNotebookHubConfig: vi.fn(),
		probeComputeNode: vi.fn(),
		setComputeNodeMaintenance: vi.fn(),
		retireComputeNode: vi.fn(),
	},
}));

describe("ComputeNodeManagementView", () => {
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
		vi.mocked(adminApi.listComputeNodes).mockResolvedValue([
			{
				id: "node-1",
				nodeCode: "hygon-train-01",
				displayName: "海光训练节点-1（设计专用）",
				nodeRole: "DCU_TRAINING",
				dataDomain: "DESIGN",
				arch: "x86_64",
				mgmtIp: "10.0.0.11",
				dataIp100g: "10.100.0.11",
				cpuModel: "Hygon 7491",
				cpuSockets: 2,
				cpuCoresTotal: 128,
				memoryTotalGb: 768,
				expectedDcuCount: 8,
				expectedDcuModel: "BW100-E5x16",
				agentUrl: "http://10.100.0.11:9108",
				agentTokenConfigured: true,
				adminStatus: "ACTIVE",
				healthStatus: "ONLINE",
				schedulable: true,
				totalDcuCount: 8,
				healthyDcuCount: 8,
				allocatedDcuCount: 1,
				freeDcuCount: 7,
				activeSessionCount: 1,
				consecutiveProbeFailures: 0,
				metricsStale: false,
				accelerators: [],
			},
		]);
		vi.mocked(adminApi.listNotebookProfiles).mockResolvedValue([]);
		vi.mocked(adminApi.listNotebookSessions).mockResolvedValue([]);
		vi.mocked(adminApi.listNotebookOrphans).mockResolvedValue([]);
		vi.mocked(adminApi.getNotebookHubConfig).mockResolvedValue({
			enabled: true,
			hubInternalUrl: "http://dts-jupyterhub:8000",
			hubPublicBasePath: "/jupyter",
			apiTokenConfigured: true,
			portRangeStart: 30000,
			portRangeEnd: 30999,
			defaultIdleTimeoutMinutes: 120,
			dcuIdleTimeoutMinutes: 60,
			probeIntervalSeconds: 30,
			probeFailureThreshold: 3,
			allowCrossDomainScheduling: true,
		});
	});

	afterEach(async () => {
		await act(async () => {
			root.unmount();
		});
		container.remove();
	});

	it("renders Hygon compute node inventory, hardware summary, and BW100 free cards", async () => {
		const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
		await act(async () => {
			root.render(
				<QueryClientProvider client={qc}>
					<ComputeNodeManagementView />
				</QueryClientProvider>,
			);
		});
		await act(async () => {
			await new Promise((r) => setTimeout(r, 30));
		});

		expect(container.textContent).toContain("海光训练节点-1（设计专用）");
		expect(container.textContent).toContain("Hygon 7491");
		expect(container.textContent).toContain("768 GB");
		expect(container.textContent).toContain("空闲 7 / 8");
	});
});
