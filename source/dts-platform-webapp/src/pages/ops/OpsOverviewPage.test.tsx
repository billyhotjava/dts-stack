// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";

const api = vi.hoisted(() => ({
	overview: vi.fn(),
	alerts: vi.fn(),
	devCenterMetrics: vi.fn(),
	externalRuns: vi.fn(),
	getTasks: vi.fn(),
	getGovernanceOverview: vi.fn(),
	getExecutionsObservability: vi.fn(),
	getModelingAuthorization: vi.fn(),
	navigate: vi.fn(),
	openLogPreview: vi.fn(),
}));

vi.mock("react-router", async (original) => ({
	...(await original<typeof import("react-router")>()),
	useNavigate: () => api.navigate,
}));
vi.mock("@/api/modelingAccessApi", () => ({
	getModelingAuthorization: api.getModelingAuthorization,
}));
vi.mock("@/api/services/opsService", () => ({
	default: {
		overview: api.overview,
		alerts: api.alerts,
		devCenterMetrics: api.devCenterMetrics,
		externalRuns: api.externalRuns,
	},
}));
vi.mock("@/api/ingestion", () => ({
	ingestionTaskAPI: {
		getTasks: api.getTasks,
		getGovernanceOverview: api.getGovernanceOverview,
		getExecutionsObservability: api.getExecutionsObservability,
	},
}));
vi.mock("@/components/log-preview/LogPreviewContext", () => ({
	useLogPreview: () => ({ openLogPreview: api.openLogPreview }),
}));
vi.mock("@/components/chart/chart", () => ({
	Chart: () => <div data-testid="mock-chart" />,
}));
vi.mock("@/components/page-header", () => ({
	PageHeader: ({ title, actions }: { title: string; actions?: React.ReactNode }) => (
		<div>
			<h1>{title}</h1>
			{actions}
		</div>
	),
}));
vi.mock("antd", async (original) => {
	const actual = await original<typeof import("antd")>();
	return {
		...actual,
		Select: ({ value, options = [], onChange, placeholder }: any) => (
			<select
				aria-label={placeholder}
				value={value ?? ""}
				onChange={(event) => onChange?.(event.target.value || undefined)}
			>
				<option value="">{placeholder || ""}</option>
				{options.map((option: any) => (
					<option key={option.value} value={option.value}>
						{option.label}
					</option>
				))}
			</select>
		),
	};
});

import OpsOverviewPage from "./OpsOverviewPage";

let root: Root;
let container: HTMLDivElement;

beforeAll(() => {
	Object.defineProperty(window, "matchMedia", {
		value: () => ({
			matches: false,
			addListener: () => {},
			removeListener: () => {},
			addEventListener: () => {},
			removeEventListener: () => {},
			dispatchEvent: () => false,
		}),
		configurable: true,
	});
	globalThis.ResizeObserver = class {
		observe() {}
		unobserve() {}
		disconnect() {}
	};
});

beforeEach(() => {
	vi.resetAllMocks();
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);

	api.overview.mockResolvedValue({ totalRuns: 10, successRate: 80, alerts: 1, running: 0 });
	api.alerts.mockResolvedValue([]);
	api.externalRuns.mockResolvedValue([]);
	api.getTasks.mockResolvedValue({ content: [] });
	api.getGovernanceOverview.mockResolvedValue(null);
	api.getExecutionsObservability.mockResolvedValue(null);
	api.devCenterMetrics.mockResolvedValue({
		summary: { failureRate: 20 },
		trend: [],
		availableOwnerDepts: ["1202", "1203"],
		availablePlans: [
			{ id: "a1ad19fc-e380-4893-a104-06f8859156fa", name: "部门公共层", ownerDept: "1202", status: "DRAFT" },
			{ id: "50a35736-2f31-4249-93ce-5328177e9783", name: "部门公共层", ownerDept: "1203", status: "DRAFT" },
		],
		topFailures: [
			{
				entryKey: "DBT_RUN",
				planId: "50a35736-2f31-4249-93ce-5328177e9783",
				planName: "部门公共层",
				artifactName: "biz_dwd_quality_issue_v2",
				totalRuns: 5,
				failedRuns: 1,
				failureRate: 20,
			},
		],
	});
});

afterEach(() => {
	act(() => root.unmount());
	container.remove();
});

async function mount() {
	await act(async () => {
		root.render(
			<MemoryRouter>
				<OpsOverviewPage />
			</MemoryRouter>,
		);
	});
	await act(async () => Promise.resolve());
}

it("labels duplicate department public layer plans with department names in filters and top failures", async () => {
	api.getModelingAuthorization.mockResolvedValue({
		departments: [
			{ code: "1202", name: "财务部" },
			{ code: "1203", name: "信息部" },
		],
	});

	await mount();

	const planOptions = Array.from(
		container.querySelectorAll<HTMLOptionElement>('select[aria-label="项目空间"] option'),
		(option) => option.textContent,
	).slice(1);
	expect(planOptions).toEqual(["财务部 · 部门公共层", "信息部 · 部门公共层"]);

	const deptOptions = Array.from(
		container.querySelectorAll<HTMLOptionElement>('select[aria-label="所属部门"] option'),
		(option) => ({ value: option.value, label: option.textContent }),
	).slice(1);
	expect(deptOptions).toEqual([
		{ value: "1202", label: "财务部" },
		{ value: "1203", label: "信息部" },
	]);

	expect(container.textContent).toContain("信息部 · 部门公共层");
	expect(container.textContent).not.toContain("部门公共层 (a1ad19fc)");
});

it("falls back to department code labels on outage and recovers department names on reload", async () => {
	api.getModelingAuthorization.mockRejectedValueOnce(new Error("503")).mockResolvedValueOnce({
		departments: [
			{ code: "1202", name: "财务部" },
			{ code: "1203", name: "信息部" },
		],
	});

	await mount();

	const planOptions = () =>
		Array.from(
			container.querySelectorAll<HTMLOptionElement>('select[aria-label="项目空间"] option'),
			(option) => option.textContent,
		).slice(1);
	const deptOptions = () =>
		Array.from(
			container.querySelectorAll<HTMLOptionElement>('select[aria-label="所属部门"] option'),
			(option) => ({ value: option.value, label: option.textContent }),
		).slice(1);

	expect(planOptions()).toEqual(["部门 1202 · 部门公共层", "部门 1203 · 部门公共层"]);
	expect(deptOptions()).toEqual([
		{ value: "1202", label: "部门 1202" },
		{ value: "1203", label: "部门 1203" },
	]);

	const entrySelect = container.querySelector<HTMLSelectElement>('select[aria-label="入口类型"]');
	expect(entrySelect).not.toBeNull();
	await act(async () => {
		if (!entrySelect) return;
		const setter = Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, "value")?.set;
		setter?.call(entrySelect, "DBT_RUN");
		entrySelect.dispatchEvent(new Event("change", { bubbles: true }));
	});
	await act(async () => Promise.resolve());

	expect(planOptions()).toEqual(["财务部 · 部门公共层", "信息部 · 部门公共层"]);
	expect(deptOptions()).toEqual([
		{ value: "1202", label: "财务部" },
		{ value: "1203", label: "信息部" },
	]);
});
