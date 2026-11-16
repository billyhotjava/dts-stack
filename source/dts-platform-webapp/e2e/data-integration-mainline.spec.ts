import { readFileSync } from "node:fs";
import { expect, type Page, test } from "@playwright/test";

const executablePath = process.env.PLAYWRIGHT_EXECUTABLE_PATH;

test.use({
	baseURL: process.env.E2E_BASE_URL ?? "http://127.0.0.1:3001",
	...(executablePath ? { launchOptions: { executablePath } } : {}),
});

type SeedNode = {
	key: string;
	path: string;
	icon?: string;
	titleKey: string;
	title: string;
	externalLink?: string;
	children?: SeedNode[];
};

const seed = JSON.parse(
	readFileSync(
		new URL("../../dts-admin/src/main/resources/config/data/portal-menu-seed.json", import.meta.url),
		"utf8",
	),
) as { portalNavSections: SeedNode[] };

let menuId = 1;
const toMenuTree = (node: SeedNode, sectionKey: string, parentPath = ""): Record<string, unknown> => {
	const path = node.externalLink || `${parentPath}/${node.path}`.replace(/\/{2,}/g, "/");
	return {
		id: menuId++,
		name: node.titleKey,
		displayName: node.title,
		path,
		icon: node.icon,
		deleted: false,
		metadata: JSON.stringify({ key: node.key, sectionKey, titleKey: node.titleKey, title: node.title }),
		children: (node.children ?? []).map((child) => toMenuTree(child, sectionKey, path)),
	};
};

const menuTree = seed.portalNavSections.map((node) => toMenuTree(node, node.key));

async function installReadOnlyFixture(page: Page) {
	await page.addInitScript(() => {
		const now = String(Date.now());
		window.localStorage.setItem(
			"dts.platform.userStore",
			JSON.stringify({
				state: {
					userInfo: {
						username: "data-integration-e2e",
						fullName: "Data Integration E2E",
						roles: ["ROLE_OP_ADMIN"],
						permissions: [],
						enabled: true,
					},
					userToken: { authenticated: true },
				},
				version: 0,
			}),
		);
		window.localStorage.setItem("dts.platform.session.loginTs", now);
		window.localStorage.setItem("dts.platform.session.lastActivity", now);
	});

	await page.route("**/runtime-config.js", (route) =>
		route.fulfill({ status: 200, contentType: "application/javascript", body: "window.__RUNTIME_CONFIG__ = {};" }),
	);
	await page.route(/^https?:\/\/[^/]+\/(?:(?:platform|admin|analytics|bi)\/)?api\//, (route) => {
		const { pathname } = new URL(route.request().url());
		let data: unknown = { authenticated: true };
		if (pathname.endsWith("/infra/data-source-selections")) {
			data = {
				items: [
					{
						id: "e2e-source-1",
						name: "核心订单库",
						type: "postgresql",
						connectorName: "PostgreSQL",
						status: "ACTIVE",
						heartbeatStatus: "UP",
					},
				],
			};
		} else if (pathname.endsWith("/ingestion/tasks/list")) {
			data = {
				content: [
					{
						id: 103,
						name: "订单增量接入",
						description: "核心订单数据增量入湖",
						sourceType: "postgresqlreader",
						sourceDataSourceId: "e2e-source-1",
						sourceConfig: { selectedTables: ["orders"] },
						syncMode: "incremental",
						status: "active",
						lastExecutionStatus: "SUCCESS",
						lastExecutedAt: "2026-08-29T08:30:00Z",
						createdBy: "数据集成管理员",
						classificationSeal: { effectiveLevel: "INTERNAL" },
					},
				],
				totalElements: 1,
				totalPages: 1,
				number: 0,
				size: 10,
			};
		} else if (pathname.endsWith("/infra/data-sources")) data = [];
		else if (pathname.endsWith("/menu/tree")) data = menuTree;
		return route.fulfill({
			status: 200,
			contentType: "application/json",
			body: JSON.stringify({ status: 200, data, message: "OK" }),
		});
	});
}

test("数据集成原型主线保留表格概览、连接管理与旧详情重定向", async ({ page }) => {
	await page.setViewportSize({ width: 1366, height: 768 });
	const pageErrors: string[] = [];
	const consoleErrors: string[] = [];
	const failedRequests: string[] = [];
	page.on("pageerror", (error) => pageErrors.push(error.message));
	page.on("console", (message) => {
		if (message.type() === "error") consoleErrors.push(message.text());
	});
	page.on("requestfailed", (request) => failedRequests.push(`${request.method()} ${request.url()}`));
	await installReadOnlyFixture(page);

	await page.goto("/#/foundation/data-sources");
	await expect(
		page.getByRole("heading", { name: "接入概览", exact: true }),
		`页面未加载。page errors: ${pageErrors.join(" | ")}; console errors: ${consoleErrors.join(" | ")}; failed requests: ${failedRequests.join(" | ")}`,
	).toBeVisible();
	const overviewTable = page.getByRole("table").first();
	await expect(overviewTable).toBeVisible();
	await expect(overviewTable.getByRole("button", { name: "订单增量接入", exact: true })).toBeVisible();
	for (const heading of [
		"接入名称",
		"接入方式",
		"来源 / 资源",
		"同步模式",
		"生命周期",
		"健康状态",
		"最近运行",
		"操作",
	]) {
		await expect(overviewTable.getByRole("columnheader", { name: heading, exact: true })).toBeVisible();
	}
	await expect(overviewTable.getByRole("columnheader", { name: "负责人 / 密级", exact: true })).toHaveCount(0);

	await page.getByRole("button", { name: "新建接入", exact: true }).click();
	for (const item of ["数据库接入", "API 接入", "离线文件接入"]) {
		await expect(page.getByRole("menuitem", { name: item, exact: true })).toBeVisible();
	}
	await page.keyboard.press("Escape");

	await page.goto("/#/foundation/connections");
	await expect(page.getByRole("heading", { name: "连接管理", exact: true })).toBeVisible();
	const connectionsTable = page.getByRole("table").first();
	await expect(connectionsTable).toBeVisible();
	for (const heading of ["名称", "类型", "连接器", "地址 / JDBC", "归属部门", "状态", "最近验证", "操作"]) {
		await expect(connectionsTable.getByRole("columnheader", { name: heading, exact: true })).toBeVisible();
	}

	await page.goto("/#/foundation/data-sources/e2e-legacy-redirect");
	await expect(page).toHaveURL(/\/#\/foundation\/connections\/e2e-legacy-redirect(?:[?#]|$)/);

	await page.goto("/#/explore/etl/orchestration");
	await expect(page).toHaveURL(/\/#\/foundation\/data-sources(?:[?#]|$)/);
	await expect(page.getByRole("heading", { name: "接入概览", exact: true })).toBeVisible();
	await expect(page.getByText("任务编排", { exact: true })).toHaveCount(0);
	await page.screenshot({ path: "/tmp/sprint103-data-integration-1366x768.png", fullPage: true });

	await page.setViewportSize({ width: 390, height: 844 });
	await page.goto("/#/foundation/data-sources");
	await expect(page.getByRole("heading", { name: "接入概览", exact: true })).toBeVisible();
	await expect(page.getByText("任务编排", { exact: true })).toHaveCount(0);
	await page.screenshot({ path: "/tmp/sprint103-data-integration-390x844.png", fullPage: true });

	expect(pageErrors, `页面运行时异常：\n${pageErrors.join("\n")}`).toEqual([]);
	expect(consoleErrors, `控制台异常：\n${consoleErrors.join("\n")}`).toEqual([]);
	expect(failedRequests, `失败请求：\n${failedRequests.join("\n")}`).toEqual([]);
});

test("F2 运行历史按提交编号跟踪并显示文件原值与留存限制（模拟接口）", async ({ page }, testInfo) => {
	test.setTimeout(90_000);
	await page.setViewportSize({ width: 1366, height: 768 });
	const errors: string[] = [];
	const requests: string[] = [];
	page.on("pageerror", (error) => errors.push(error.message));
	page.on("request", (request) => requests.push(new URL(request.url()).pathname));
	await installReadOnlyFixture(page);
	const task = {
		id: 103,
		name: "月度预算文件接入",
		status: "active",
		sourceType: "excelreader",
		syncMode: "full_refresh",
		revisionNumber: 1,
		revisionState: "ACTIVE",
		airflowEnabled: true,
		sourceConfig: {
			_fileId: "historical-file",
			_fileLanding: { landingMode: "create_new", loadMode: "replace", targetTable: "public.ods_budget" },
		},
		destinationConfig: { table: ["public.ods_budget"] },
		classificationSeal: { effectiveLevel: "INTERNAL" },
	};
	const previous = {
		id: 90,
		taskId: 103,
		executionId: "run-90",
		status: "success",
		fileSource: true,
		createdAt: "2026-11-16T00:00:00Z",
		endTime: "2026-11-16T00:00:02Z",
		triggerMode: "MANUAL",
		rowsRead: 2,
		rowsWritten: 2,
	};
	const waiting = {
		id: 91,
		taskId: 103,
		executionId: "preparing-91",
		status: "preparing",
		resourceReserved: false,
		createdAt: "2026-11-17T00:00:00Z",
		triggerMode: "MANUAL",
	};
	await page.route("**/api/ingestion/**", async (route) => {
		const pathname = new URL(route.request().url()).pathname;
		let data: unknown;
		if (pathname.endsWith("/tasks/103")) data = task;
		else if (pathname.endsWith("/revisions"))
			data = [{ id: 201, taskId: 103, revisionNumber: 1, revisionState: "ACTIVE", configChecksum: "a".repeat(64) }];
		else if (pathname.endsWith("/history-sync"))
			data = { status: "SUCCESS", checkedAt: "2026-11-17T00:00:00Z", message: "历史记录已同步" };
		else if (pathname.endsWith("/executions/latest")) data = previous;
		else if (pathname.endsWith("/executions")) data = { content: [previous], totalElements: 1 };
		else if (pathname.endsWith("/execute/async"))
			data = { taskId: 103, executionId: 91, status: "submitted", pollIntervalMs: 1000 };
		else if (pathname.endsWith("/executions/91")) data = waiting;
		else if (pathname.endsWith("/runtime-artifacts"))
			data = {
				executionId: 90,
				manifestChecksum: "a".repeat(64),
				eligible: false,
				reason: "运行文件仍在留存期内",
				retainUntil: "2026-11-23T00:00:02Z",
				cleanedAt: null,
				files: [{ kind: "job", name: "execution-90.json", bytes: 2048, sha256: "b".repeat(64), present: true }],
			};
		else if (pathname.endsWith("/file-source"))
			data = {
				fileId: "historical-file",
				fileHash: "a".repeat(64),
				fileType: "excel",
				originalName: "月度预算.xlsx",
				sheetName: "预算",
				sheetIndex: 0,
				rowNumberKind: "WORKSHEET_ROW",
				contractVersion: 1,
				positionVerified: true,
				reason: null,
			};
		else if (pathname.endsWith("/source-rows/lookup")) {
			const request = route.request().postDataJSON();
			expect(request).toMatchObject({
				fileId: "historical-file",
				fileChecksum: "a".repeat(64),
				rowNumber: 7,
				sheetName: "预算",
			});
			data = {
				fileId: "historical-file",
				fileChecksum: "a".repeat(64),
				fileType: "excel",
				sheetName: "预算",
				sheetIndex: 0,
				rowNumber: 7,
				rowNumberKind: "WORKSHEET_ROW",
				headerCells: [{ value: "区域" }, { value: "备注" }],
				cells: [
					{
						columnIndex: 0,
						address: "A7",
						type: "STRING",
						value: "  北区  ",
						formula: null,
						cachedType: null,
						numberFormat: null,
					},
					{
						columnIndex: 1,
						address: "B7",
						type: "STRING",
						value: "",
						formula: null,
						cachedType: null,
						numberFormat: null,
					},
				],
			};
		} else data = [];
		await route.fulfill({
			status: 200,
			contentType: "application/json",
			body: JSON.stringify({ status: 200, data, message: "OK" }),
		});
	});
	await page.goto("/#/foundation/data-sources/access/103");
	await page.getByRole("tab", { name: "运行历史", exact: true }).click();
	await expect(page.getByRole("button", { name: "运行文件", exact: true })).toBeVisible();
	await page.screenshot({ path: testInfo.outputPath("f2-history-1366x768.png"), fullPage: true });
	await page.getByRole("button", { name: "运行文件", exact: true }).click();
	const artifacts = page.getByRole("dialog", { name: "运行文件留存" });
	await expect(artifacts.getByText("运行文件仍在留存期内")).toBeVisible();
	await expect(artifacts.getByRole("button", { name: "回收文件", exact: true })).toBeDisabled();
	await expect(artifacts.getByText("execution-90.json", { exact: true })).toBeVisible();
	await page.screenshot({ path: testInfo.outputPath("f2-artifact-retention-1366x768.png"), fullPage: true });
	await artifacts.getByRole("button", { name: "Close", exact: true }).click();
	await page.getByRole("button", { name: "文件来源", exact: true }).click();
	const source = page.getByRole("dialog", { name: "本次运行的文件来源" });
	await source.getByRole("spinbutton", { name: "原文件行号" }).fill("7");
	await source.getByRole("button", { name: "查看原始值", exact: true }).click();
	await expect(source.getByText("原文件第7行", { exact: false })).toBeVisible();
	await expect(source.getByText("空字符串", { exact: true })).toBeVisible();
	expect(await source.textContent()).toContain("  北区  ");
	await page.screenshot({ path: testInfo.outputPath("f2-original-row-1366x768.png"), fullPage: true });
	await page.setViewportSize({ width: 390, height: 844 });
	const bounds = await source.boundingBox();
	expect(bounds?.x).toBeGreaterThanOrEqual(0);
	expect(bounds?.width).toBeLessThanOrEqual(390);
	await page.screenshot({ path: testInfo.outputPath("f2-original-row-390x844.png"), fullPage: true });
	await source.getByRole("button", { name: "Close", exact: true }).click();
	await page.setViewportSize({ width: 1366, height: 768 });
	const latestReads = requests.filter((path) => path.endsWith("/executions/latest")).length;
	await page.getByRole("button", { name: "执行任务", exact: true }).click();
	await expect.poll(() => requests.filter((path) => path.endsWith("/executions/91")).length).toBeGreaterThan(0);
	await expect(page.getByRole("dialog").getByText("资源", { exact: false }).first()).toBeVisible();
	expect(requests.filter((path) => path.endsWith("/executions/latest")).length).toBe(latestReads);
	await expect(page.getByRole("dialog").getByRole("progressbar")).toHaveCount(0);
	await page.screenshot({ path: testInfo.outputPath("f2-submitted-execution-1366x768.png"), fullPage: true });
	await page.getByRole("button", { name: "最小化", exact: true }).click();
	expect(requests.filter((path) => path.endsWith("/runtime-artifacts/cleanup"))).toEqual([]);
	expect(errors).toEqual([]);
});
