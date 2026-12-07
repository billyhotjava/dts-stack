import { readFileSync } from "node:fs";
import { expect, type Page, type Route, test } from "@playwright/test";

type Scenario = "success" | "empty" | "error";

type SeedNode = {
	key: string;
	path: string;
	titleKey: string;
	title: string;
	icon?: string;
	externalLink?: string;
	children?: SeedNode[];
};

const menuSeed = JSON.parse(
	readFileSync(
		new URL("../../dts-admin/src/main/resources/config/data/portal-menu-seed.json", import.meta.url),
		"utf8",
	),
) as { portalNavSections: SeedNode[] };

function platformEnvelope(data: unknown) {
	return JSON.stringify({ status: 200, data, message: "OK" });
}

function menuTree() {
	let menuId = 1;
	const mapNode = (node: SeedNode, sectionKey: string, parentPath = ""): Record<string, unknown> => {
		const path = node.externalLink || `${parentPath}/${node.path}`.replace(/\/{2,}/g, "/");
		return {
			id: menuId++,
			name: node.titleKey,
			displayName: node.title,
			path,
			icon: node.icon,
			deleted: false,
			metadata: JSON.stringify({
				key: node.key,
				sectionKey,
				entryKey: node.key,
				titleKey: node.titleKey,
				title: node.title,
				icon: node.icon,
			}),
			children: (node.children || []).map((child) => mapNode(child, sectionKey, path)),
		};
	};
	return menuSeed.portalNavSections.map((node) => mapNode(node, node.key));
}

async function json(route: Route, data: unknown, envelope = false, status = 200) {
	await route.fulfill({
		status,
		contentType: "application/json",
		body: envelope ? platformEnvelope(data) : JSON.stringify(data),
	});
}

async function installIdentity(page: Page) {
	await page.addInitScript(() => {
		const now = String(Date.now());
		localStorage.setItem(
			"dts.platform.userStore",
			JSON.stringify({
				state: {
					userInfo: {
						username: "data-portal-viewer",
						fullName: "数据门户用户",
						roles: ["ROLE_INST_DATA_OWNER"],
						permissions: ["read", "write"],
						enabled: true,
					},
					userToken: { accessToken: "data-portal-mock-token" },
				},
				version: 0,
			}),
		);
		localStorage.setItem("dts.platform.session.loginTs", now);
		localStorage.setItem("dts.platform.session.lastActivity", now);
	});
}

async function installApis(page: Page, scenario: Scenario, canManage = false, portalOnly = false) {
	const screens = [
		{ id: 101, name: "项目进度总览", domainId: "project", publishedVersionNo: 3, displayOrder: 20 as number | null },
		{ id: 102, name: "项目风险跟踪", domainId: "project", publishedVersionNo: 1, displayOrder: 10 as number | null },
		{ id: 103, name: "草稿", domainId: "project", publishedVersionNo: null, displayOrder: null },
		{ id: 104, name: "其他大屏", domainId: null, publishedVersionNo: 1, displayOrder: null },
	];
	await page.route(/^https?:\/\/[^/]+\/(?:bi\/api\/|api\/)/, async (route) => {
		const url = new URL(route.request().url());
		const path = url.pathname;
		if (path === "/api/session/status") return json(route, { authenticated: true, remainingSeconds: 3600 }, true);
		if (path === "/api/keycloak/auth/refresh") return json(route, { authenticated: true, expiresIn: 3600 }, true);
		if (path === "/api/menu/tree") return json(route, menuTree().filter((item) => !portalOnly || item.path !== "/bi/screens"), true);
		if (path === "/api/catalog/domains/tree") return json(route, [
			{ id: "business", name: "研究所业务", children: [{ id: "project", name: "项目管理域" }] },
		], true);
		if (path === "/bi/api/data-portal") return json(route, { items: [
			{ id: 31, content_type: "SCREEN", content_id: 101 }, { id: 32, content_type: "DASHBOARD", content_id: 201 },
		] });
		if (path === "/bi/api/screens") {
			if (scenario === "error") return json(route, {}, false, 503);
			const rows = url.searchParams.get("publishedOnly") ? screens.filter((s) => s.publishedVersionNo) : screens;
			return json(route, scenario === "empty" ? [] : rows.map((row) => ({ ...row, canRead: true, canManage })));
		}
		if (path.endsWith("/display-order")) {
			expect(route.request().method()).toBe("PATCH");
			const screen = screens.find((row) => path === `/bi/api/screens/${row.id}/display-order`)!;
			screen.displayOrder = route.request().postDataJSON().displayOrder;
			return route.fulfill({ status: 204 });
		}
		if (/^\/bi\/api\/screens\/\d+$/.test(path)) {
			expect(url.searchParams.get("mode")).toBe("published");
			expect(url.searchParams.get("fallbackDraft")).toBe("false");
			return json(route, { ...screens[0], sourceMode: "published", width: 1920, height: 1080, components: [] });
		}
		return json(route, [], !path.startsWith("/bi/api/"));
	});
}

function collectFailures(page: Page) {
	const consoleErrors: string[] = [];
	const pageErrors: string[] = [];
	const failedResponses: string[] = [];
	page.on("console", (message) => {
		if (message.type() === "error") consoleErrors.push(message.text());
	});
	page.on("pageerror", (error) => pageErrors.push(error.message));
	page.on("response", (response) => {
		if (response.status() >= 400) failedResponses.push(`${response.status()} ${new URL(response.url()).pathname}`);
	});
	return { consoleErrors, pageErrors, failedResponses };
}

test("orders published screens in both pages and keeps filters when returning from preview", async ({ page }, testInfo) => {
	await installIdentity(page);
	await installApis(page, "success", true);
	const failures = collectFailures(page);
	await page.goto("/#/bi/screens");
	await page.getByTestId("analytics-screen-more-101").click();
	await page.getByText("设置显示顺序", { exact: true }).click();
	const dialog = page.getByRole("dialog");
	await dialog.getByRole("textbox").fill("5");
	await page.screenshot({ path: testInfo.outputPath("screen-display-order.png") });
	await dialog.getByRole("button", { name: /保\s*存/ }).click();
	await expect(dialog).toHaveCount(0);
	await expect(page.locator("tbody tr[data-row-key]").first()).toHaveAttribute("data-row-key", "101");
	await page.goto("/#/bi/portal");
	await expect(page.getByTestId("data-portal-page")).toBeVisible();
	await expect(page.locator("thead th")).toHaveText(["名称", "有效密级"]);
	await page.getByTestId("analytics-screen-domain-select").selectOption("business");
	await expect(page).toHaveURL(/domain=business/);
	await page.getByPlaceholder("搜索大屏名称或描述").fill("项目");
	await expect(page.locator("tbody tr[data-row-key]")).toHaveCount(2);
	await expect(page.locator("tbody tr[data-row-key]").first()).toHaveAttribute("data-row-key", "101");
	await page.screenshot({ path: testInfo.outputPath("portal-1366.png") });
	await page.getByRole("link", { name: "项目进度总览" }).click();
	await expect(page.getByTestId("data-portal-runtime")).toHaveAttribute("src", /mode=published&fallbackDraft=false/);
	await page.getByText("返回大屏列表").click();
	await expect(page.getByTestId("analytics-screen-domain-select")).toHaveValue("business");
	await expect(page.getByPlaceholder("搜索大屏名称或描述")).toHaveValue("项目");
	expect(failures).toEqual({ consoleErrors: [], pageErrors: [], failedResponses: [] });
});

test("shows all domains on desktop and resolves old portal bookmarks", async ({ page }, testInfo) => {
	await page.setViewportSize({ width: 1920, height: 930 });
	await installIdentity(page);
	await installApis(page, "success", false, true);
	await page.goto("/#/bi/portal");
	await expect(page.getByTestId("data-portal-page").getByRole("link", { name: "大屏管理" })).toHaveCount(0);
	await page.getByRole("tree").getByText("未归类").click();
	await expect(page.getByRole("link", { name: "其他大屏" })).toBeVisible();
	await page.getByRole("tree").getByText("项目管理域").click();
	await expect(page.locator("tbody tr[data-row-key]")).toHaveCount(2);
	await page.screenshot({ path: testInfo.outputPath("portal-1920.png") });
	await page.goto("/#/bi/portal/item/31");
	await expect(page.frameLocator('iframe[data-testid="data-portal-runtime"]').getByTestId("analytics-screen-preview")).toBeVisible();
	await page.goto("/#/bi/portal/item/32");
	await expect(page).toHaveURL(/\/bi\/portal$/);
	await page.goto("/#/bi/portal/103");
	await expect(page.getByText(/该大屏当前不可用/)).toBeVisible();
});

test("shows an empty published catalog on a narrow viewport", async ({ page }, testInfo) => {
	await page.setViewportSize({ width: 820, height: 720 });
	await installIdentity(page);
	await installApis(page, "empty");
	await page.goto("/#/bi/portal");
	await expect(page.getByTestId("data-portal-empty")).toBeVisible();
	await expect(page.getByTestId("analytics-screen-domain-select")).toBeVisible();
	await page.screenshot({ path: testInfo.outputPath("portal-820.png") });
});

test("shows a retryable list error", async ({ page }) => {
	await installIdentity(page);
	await installApis(page, "error");
	await page.goto("/#/bi/portal");
	await expect(page.getByTestId("data-portal-error")).toBeVisible();
	await expect(page.getByRole("button", { name: "重新加载" })).toBeVisible();
});

test("keeps screen management direct and nests the data portal under BI analysis", async ({ page }) => {
	await installIdentity(page);
	await installApis(page, "empty");
	const failures = collectFailures(page);

	await page.goto("/#/bi/screens");
	await expect(page.getByRole("heading", { name: "大屏管理", exact: true })).toBeVisible();
	const navigation = page.getByRole("navigation").first();
	await navigation.getByText("数据分析与服务", { exact: true }).last().click();
	const screenLink = navigation.locator('a[href*="/bi/screens"]').last();
	await expect(screenLink).toBeVisible();
	await expect(screenLink).toContainText("数据大屏");

	const businessIntelligence = navigation.getByText("商业智能应用", { exact: true }).last();
	if (!(await navigation.getByText("BI 分析", { exact: true }).last().isVisible())) {
		await businessIntelligence.click();
	}
	const biAnalysis = navigation.getByText("BI 分析", { exact: true }).last();
	if (!(await navigation.getByText("数据门户", { exact: true }).last().isVisible())) {
		await biAnalysis.click();
	}

	const portalLink = navigation.locator('a[href*="/bi/portal"]').last();
	await expect(portalLink).toBeVisible();
	await expect(portalLink).toContainText("数据门户");


	await portalLink.click();
	await expect(page).toHaveURL(/\/#\/bi\/portal$/);
	await expect(page.getByRole("heading", { name: "数据门户", exact: true })).toBeVisible();

	await screenLink.click();
	await expect(page).toHaveURL(/\/#\/bi\/screens$/);
	await expect(page.getByRole("heading", { name: "大屏管理", exact: true })).toBeVisible();
	expect(failures).toEqual({ consoleErrors: [], pageErrors: [], failedResponses: [] });
});
