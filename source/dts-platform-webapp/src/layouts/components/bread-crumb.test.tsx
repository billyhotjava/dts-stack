// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { createMemoryRouter, RouterProvider } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";

const views = [
	["business-domains", "业务分类与数据域"],
	["processes", "业务过程"],
	["layers", "数仓分层"],
	["marts", "数据集市"],
	["subjects", "主题域"],
] as const;
let opsMenuPath: string | undefined;
vi.mock("@/locales/use-locale", () => ({ default: () => ({ t: (value: string) => value }) }));
vi.mock("@/layouts/dashboard/nav", () => ({
	useFilteredNavData: () => [
		{
			items: [
				{
					path: "/data-architecture",
					title: "数仓规划",
					children: views.map(([view, title]) => ({ path: `/data-architecture?view=${view}`, title })),
				},
				{ path: "/workbench", title: "工作台" },
				{
					path: "/foundation",
					title: "数据集成",
					children: [{ path: "/foundation/connections", title: "连接管理" }],
				},
				{
					path: "/modeling",
					title: "数据建模",
					children: [
						{
							path: "/modeling/standards",
							title: "数据标准",
							children: [{ path: "/data-modeling/standards/fields", title: "字段标准" }],
						},
					],
				},
				{
					path: "/governance",
					title: "数据治理",
				},
				{
					path: "/studio",
					title: "数据开发与运维",
					children: [
						{
							path: "/studio/ops-center",
							title: "运维中心",
							children: [
								{ path: "/ops/overview", title: "运行概览" },
								{ path: "/ops/instances", title: "任务实例监控" },
								{ path: "/ops/alerts", title: "告警" },
								{ path: "/ops/backfill", title: "补数" },
							].filter(({ path }) => !opsMenuPath || path === opsMenuPath),
						},
					],
				},
			],
		},
	],
}));

import BreadCrumb from "./bread-crumb";

let root: Root;
let container: HTMLDivElement;
beforeEach(() => {
	opsMenuPath = undefined;
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});
afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
});

it("follows all planning views, ignores unrelated parameters and preserves ordinary breadcrumbs", async () => {
	const router = createMemoryRouter(
		[
			{ path: "/data-architecture", element: <BreadCrumb /> },
			{ path: "/workbench", element: <BreadCrumb /> },
		],
		{ initialEntries: ["/data-architecture"] },
	);
	await act(async () => root.render(<RouterProvider router={router} />));
	expect(container.textContent).toContain("业务分类与数据域");
	for (const [view, title] of views) {
		await act(async () => {
			await router.navigate(`/data-architecture?active=record&view=${view}&returnPlanId=plan`);
		});
		expect(container.textContent).toContain("数仓规划");
		expect(container.querySelector('[aria-current="page"]')?.textContent).toBe(title);
	}
	await act(async () => {
		await router.navigate("/data-architecture?view=unknown");
	});
	expect(container.querySelector('[aria-current="page"]')?.textContent).toBe("业务分类与数据域");
	await act(async () => {
		await router.navigate("/workbench");
	});
	expect(container.querySelector('[aria-current="page"]')?.textContent).toBe("工作台");
});

it("falls back to the nearest menu ancestor for detail routes outside the menu (S10DC-173)", async () => {
	const router = createMemoryRouter([{ path: "/foundation/connections/:id", element: <BreadCrumb /> }], {
		initialEntries: ["/foundation/connections/7f0c9a1e-0000-0000-0000-000000000001"],
	});
	await act(async () => root.render(<RouterProvider router={router} />));
	expect(container.textContent).toContain("数据集成");
	expect(container.textContent).toContain("连接管理");
	expect(container.querySelector('[aria-current="page"]')?.textContent).toBe("详情");
});

it("resolves internal ops subpages such as /ops/logs under the ops center menu tree", async () => {
	const router = createMemoryRouter([{ path: "/ops/logs", element: <BreadCrumb /> }], {
		initialEntries: ["/ops/logs?entryKey=AIRFLOW_DAG&runId=run-1&dagId=dts_plan_a"],
	});
	await act(async () => root.render(<RouterProvider router={router} />));
	expect(container.textContent).toContain("数据开发与运维");
	expect(container.textContent).toContain("任务实例监控");
	expect(container.querySelector('[aria-current="page"]')?.textContent).toBe("日志查看");
});

it.each([
	["/ops/alerts", "告警", "/ops/events", "事件观测"],
	["/ops/backfill", "补数", "/ops/audit-evidence", "审计证据链"],
	["/ops/backfill", "补数", "/ops/release-governance", "发布治理"],
])("uses the granted %s menu for an internal operations page", async (host, hostLabel, path, label) => {
	opsMenuPath = host;
	const router = createMemoryRouter([{ path, element: <BreadCrumb /> }], { initialEntries: [path] });
	await act(async () => root.render(<RouterProvider router={router} />));
	expect(container.textContent).toContain(hostLabel);
	expect(container.querySelector('[aria-current="page"]')?.textContent).toBe(label);
});

it("resolves /governance/standards/elements to its real modeling standards menu trail instead of generic 详情", async () => {
	const router = createMemoryRouter([{ path: "/governance/standards/elements", element: <BreadCrumb /> }], {
		initialEntries: ["/governance/standards/elements"],
	});
	await act(async () => root.render(<RouterProvider router={router} />));
	expect(container.textContent).toContain("数据建模");
	expect(container.textContent).toContain("数据标准");
	expect(container.querySelector('[aria-current="page"]')?.textContent).toBe("字段标准");
	expect(container.textContent).not.toContain("详情");
});
