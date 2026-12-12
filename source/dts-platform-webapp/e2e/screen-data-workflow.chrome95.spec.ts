import { mkdirSync } from "node:fs";
import path from "node:path";
import { expect, type Locator, type Page, type Request, type Route, test } from "@playwright/test";

const SCREEN_ID = "data-workflow-e2e";
const APP_ORIGIN = new URL(process.env.E2E_BASE_URL ?? "http://127.0.0.1:4173").origin;
const EVIDENCE_DIR = path.resolve(
	process.cwd(),
	"../../worklog/v2.2.3/sprint-66-202607-bi-board-drilldown-refactoring/it/evidence/data-binding",
);

const screen = {
	id: SCREEN_ID,
	name: "数据配置流程验收大屏",
	description: "",
	width: 800,
	height: 450,
	theme: "legacy-dark",
	backgroundColor: "#0f172a",
	backgroundImage: null,
	classification: "INTERNAL",
	components: [
		{
			id: "sales-chart",
			type: "bar-chart",
			name: "区域销售额",
			x: 80,
			y: 60,
			width: 560,
			height: 300,
			zIndex: 1,
			locked: false,
			visible: true,
			config: {
				title: "区域销售额",
				_fieldMapping: { dimension: "region", measures: ["amount"] },
			},
			dataSource: {
				type: "card",
				sourceType: "card",
				cardConfig: { cardId: 42 },
			},
		},
	],
	globalVariables: [],
	schemaVersion: 1,
	sourceMode: "draft",
	updatedAt: "2026-08-29T03:45:00.000Z",
	canRead: true,
	canEdit: true,
	canPublish: true,
	canManage: true,
	canDelete: true,
	isOwner: true,
};

type CardQueryData = {
	cols: Array<{ name: string; display_name: string; base_type: string }>;
	rows: unknown[][];
};

const DEFAULT_CARD_QUERY_DATA: CardQueryData = {
	cols: [
		{ name: "region", display_name: "区域", base_type: "type/Text" },
		{ name: "amount", display_name: "销售额", base_type: "type/Decimal" },
	],
	rows: [
		["华东", 128],
		["华南", 96],
		["华北", 74],
	],
};

function fulfillJson(route: Route, body: unknown, status = 200) {
	return route.fulfill({ status, contentType: "application/json", body: JSON.stringify(body) });
}

function fulfillPlatformJson(route: Route, data: unknown) {
	return fulfillJson(route, { status: 200, data, message: "OK" });
}

function recordUnexpectedRequestFailure(request: Request) {
	const requestPath = new URL(request.url()).pathname;
	const errorText = request.failure()?.errorText ?? "";
	if (requestPath.endsWith("/edit-lock/release") && errorText.includes("ERR_ABORTED")) return null;
	return `${request.method()} ${request.url()}`;
}

async function installIdentity(page: Page) {
	await page.addInitScript(() => {
		const now = String(Date.now());
		localStorage.setItem(
			"dts.platform.userStore",
			JSON.stringify({
				state: {
					userInfo: {
						username: "screen-data-workflow-e2e",
						fullName: "大屏数据流程验收用户",
						roles: ["ROLE_OP_ADMIN", "ROLE_ANALYST"],
						permissions: ["read", "write", "publish"],
						enabled: true,
					},
					userToken: { authenticated: true, accessToken: "screen-data-workflow-mock-token" },
				},
				version: 0,
			}),
		);
		localStorage.setItem("dts.platform.session.loginTs", now);
		localStorage.setItem("dts.platform.session.lastActivity", now);
	});
}

async function installEditorRoutes(
	page: Page,
	onCardQuery: () => void,
	cardQueryData: CardQueryData = DEFAULT_CARD_QUERY_DATA,
) {
	await page.route("**/*", async (route) => {
		const request = route.request();
		const url = new URL(request.url());
		const requestPath = url.pathname;
		if (url.origin !== APP_ORIGIN) return route.continue();

		if (requestPath === "/api/session/status") {
			return fulfillPlatformJson(route, { authenticated: true, remainingSeconds: 3600 });
		}
		if (requestPath === "/api/menu/tree") return fulfillPlatformJson(route, []);
		if (requestPath === "/api/infra/screen-fonts" || requestPath === "/infra/screen-fonts") {
			return fulfillJson(route, []);
		}
		if (requestPath === "/bi/api/screen-plugins") return fulfillJson(route, []);
		if (requestPath === "/bi/api/card/42/query") {
			onCardQuery();
			return fulfillJson(route, { data: cardQueryData });
		}
		if (requestPath === "/bi/api/card") {
			return fulfillJson(route, [
				{ id: 42, name: "区域销售分析", display: "bar", type: "question", lifecycle_status: "PUBLISHED" },
			]);
		}
		if (requestPath === `/bi/api/screens/${SCREEN_ID}/edit-lock/acquire`) {
			return fulfillJson(route, {
				active: true,
				mine: true,
				ownerId: "e2e",
				ownerName: "验收用户",
				expiresAt: "2026-08-29T04:45:00.000Z",
			});
		}
		if (requestPath === `/bi/api/screens/${SCREEN_ID}/edit-lock/heartbeat`) {
			return fulfillJson(route, {
				active: true,
				mine: true,
				ownerId: "e2e",
				ownerName: "验收用户",
				expiresAt: "2026-08-29T04:45:00.000Z",
			});
		}
		if (requestPath === `/bi/api/screens/${SCREEN_ID}/edit-lock/release`) {
			return fulfillJson(route, { active: false, mine: false });
		}
		if (requestPath === `/bi/api/screens/${SCREEN_ID}/edit-lock`) {
			return fulfillJson(route, { active: true, mine: true, ownerId: "e2e", ownerName: "验收用户" });
		}
		if (requestPath === `/bi/api/screens/${SCREEN_ID}`) return fulfillJson(route, screen);
		if (requestPath.startsWith("/api/") || requestPath.startsWith("/bi/api/")) return fulfillJson(route, []);
		return route.continue();
	});
}

async function openDataWorkflow(page: Page) {
	await page.getByTestId("analytics-screen-designer").waitFor({ state: "visible", timeout: 15_000 });
	await page.getByTestId("analytics-screen-component-sales-chart").click();
	await page.locator(".designer-right-panel-tab").filter({ hasText: "数据" }).click();
	return page.getByRole("region", { name: "数据配置流程" });
}

async function readTextContrast(locator: Locator) {
	return locator.evaluate((element) => {
		type Rgba = { r: number; g: number; b: number; a: number };
		const parse = (value: string): Rgba | null => {
			const match = value.match(/rgba?\(([^)]+)\)/);
			if (!match) return null;
			const parts = match[1].split(",").map((part) => Number(part.trim()));
			if (parts.length < 3 || parts.some((part) => Number.isNaN(part))) return null;
			return { r: parts[0], g: parts[1], b: parts[2], a: parts[3] ?? 1 };
		};
		const blend = (front: Rgba, back: Rgba): Rgba => {
			const alpha = front.a + back.a * (1 - front.a);
			if (alpha === 0) return { r: 0, g: 0, b: 0, a: 0 };
			return {
				r: (front.r * front.a + back.r * back.a * (1 - front.a)) / alpha,
				g: (front.g * front.a + back.g * back.a * (1 - front.a)) / alpha,
				b: (front.b * front.a + back.b * back.a * (1 - front.a)) / alpha,
				a: alpha,
			};
		};
		const luminance = (color: Rgba) => {
			const channel = (value: number) => {
				const normalized = value / 255;
				return normalized <= 0.03928 ? normalized / 12.92 : ((normalized + 0.055) / 1.055) ** 2.4;
			};
			return 0.2126 * channel(color.r) + 0.7152 * channel(color.g) + 0.0722 * channel(color.b);
		};

		const ancestors: Element[] = [];
		for (let current: Element | null = element; current; current = current.parentElement) ancestors.push(current);
		let background: Rgba = { r: 255, g: 255, b: 255, a: 1 };
		for (const ancestor of ancestors.reverse()) {
			const layer = parse(window.getComputedStyle(ancestor).backgroundColor);
			if (layer && layer.a > 0) background = blend(layer, background);
		}
		const style = window.getComputedStyle(element);
		const foreground = parse(style.color);
		if (!foreground) return { ratio: 0, fontSize: Number.parseFloat(style.fontSize), color: style.color };
		const renderedText = blend(foreground, background);
		const light = Math.max(luminance(renderedText), luminance(background));
		const dark = Math.min(luminance(renderedText), luminance(background));
		return {
			ratio: (light + 0.05) / (dark + 0.05),
			fontSize: Number.parseFloat(style.fontSize),
			color: style.color,
		};
	});
}

test("Chrome 95 keeps the data-first editor readable and query-neutral", async ({ browser, page }) => {
	expect(browser.version()).toContain("95.0.4638.0");
	mkdirSync(EVIDENCE_DIR, { recursive: true });

	let cardQueryCount = 0;
	const pageErrors: string[] = [];
	const requestFailures: string[] = [];
	const consoleErrors: string[] = [];
	page.on("pageerror", (error) => pageErrors.push(error.message));
	page.on("requestfailed", (request) => {
		const failure = recordUnexpectedRequestFailure(request);
		if (failure) requestFailures.push(failure);
	});
	page.on("console", (message) => {
		if (message.type() === "error") consoleErrors.push(message.text());
	});
	await installIdentity(page);
	await installEditorRoutes(page, () => {
		cardQueryCount += 1;
	});

	await page.goto(`/#/bi/screens/${SCREEN_ID}/edit`, { waitUntil: "domcontentloaded" });
	const workflow = await openDataWorkflow(page);
	await expect(workflow.getByText("已读取 2 个字段 · 3 行样例", { exact: false })).toBeVisible();
	await expect(workflow.getByRole("table", { name: "当前组件样例数据" })).toBeVisible();
	await expect(workflow.getByText("已映射 2 个展示字段", { exact: false })).toBeVisible();
	expect(cardQueryCount).toBe(1);
	expect(pageErrors).toEqual([]);
	expect(requestFailures).toEqual([]);
	expect(consoleErrors).toEqual([]);

	const workflowSize = await workflow.evaluate((element) => ({
		clientWidth: element.clientWidth,
		scrollWidth: element.scrollWidth,
	}));
	expect(workflowSize.scrollWidth).toBe(workflowSize.clientWidth);
	await page.screenshot({ path: path.join(EVIDENCE_DIR, "editor-data-workflow-1366x768.png"), fullPage: true });

	await page.setViewportSize({ width: 768, height: 900 });
	await expect(workflow).toBeVisible();
	const narrowMetrics = await page.evaluate(() => ({
		clientWidth: document.documentElement.clientWidth,
		scrollWidth: document.documentElement.scrollWidth,
	}));
	expect(narrowMetrics.scrollWidth).toBe(narrowMetrics.clientWidth);
	await page.screenshot({ path: path.join(EVIDENCE_DIR, "editor-data-workflow-768x900.png"), fullPage: true });

	consoleErrors.length = 0;
	let failedQueryCount = 0;
	await page.route("**/bi/api/card/42/query", (route) => {
		failedQueryCount += 1;
		return fulfillJson(route, { message: "样例查询超时，请稍后重试" }, 504);
	});
	page.once("dialog", (dialog) => dialog.accept());
	await page.setViewportSize({ width: 1366, height: 768 });
	await page.reload({ waitUntil: "domcontentloaded" });
	const errorWorkflow = await openDataWorkflow(page);
	await expect(errorWorkflow.getByRole("alert")).toContainText("数据读取失败：样例查询超时，请稍后重试", {
		timeout: 20_000,
	});
	await expect(errorWorkflow.getByRole("table")).toHaveCount(0);
	expect(failedQueryCount).toBeGreaterThan(0);
	expect(pageErrors).toEqual([]);
	expect(requestFailures).toEqual([]);
	expect(consoleErrors.every((message) => message.includes("504"))).toBe(true);
	await page.screenshot({
		path: path.join(EVIDENCE_DIR, "editor-data-workflow-error-1366x768.png"),
		fullPage: true,
	});
});

test("Chrome 95 keeps stale mappings honest and the narrow editor operable", async ({ browser, page }) => {
	expect(browser.version()).toContain("95.0.4638.0");
	mkdirSync(EVIDENCE_DIR, { recursive: true });

	const pageErrors: string[] = [];
	const requestFailures: string[] = [];
	const consoleErrors: string[] = [];
	page.on("pageerror", (error) => pageErrors.push(error.message));
	page.on("requestfailed", (request) => {
		const failure = recordUnexpectedRequestFailure(request);
		if (failure) requestFailures.push(failure);
	});
	page.on("console", (message) => {
		if (message.type() === "error") consoleErrors.push(message.text());
	});
	await installIdentity(page);
	await installEditorRoutes(page, () => undefined, {
		cols: [{ name: "region", display_name: "区域", base_type: "type/Text" }],
		rows: [],
	});

	await page.goto(`/#/bi/screens/${SCREEN_ID}/edit`, { waitUntil: "domcontentloaded" });
	const workflow = await openDataWorkflow(page);
	await expect(workflow.getByText("已读取 1 个字段 · 0 行样例", { exact: false })).toBeVisible();
	await expect(workflow.getByText("1 项有效 · 1 失效", { exact: false })).toBeVisible();
	await expect(workflow.getByText("有 1 个映射字段在当前数据源中不存在", { exact: false })).toBeVisible();
	await expect(workflow.getByText("已映射 2 个展示字段", { exact: false })).toHaveCount(0);

	for (const locator of [
		workflow.getByText("1 数据来源", { exact: true }),
		workflow.getByText("查询成功，暂无样例行。", { exact: true }),
		workflow.getByText("样例数据仅用于当前编辑会话，不写入大屏配置。", { exact: true }),
	]) {
		const metrics = await readTextContrast(locator);
		expect(metrics.fontSize).toBeGreaterThanOrEqual(11);
		expect(metrics.ratio).toBeGreaterThanOrEqual(4.5);
	}

	await page.setViewportSize({ width: 768, height: 900 });
	const workspace = page.getByTestId("analytics-screen-workspace");
	const canvasWorkspace = page.getByTestId("analytics-screen-canvas-workspace");
	const library = page.getByTestId("analytics-screen-library-panel");
	const inspector = page.getByTestId("analytics-screen-inspector-panel");
	const [workspaceBox, canvasBox, inspectorBox] = await Promise.all([
		workspace.boundingBox(),
		canvasWorkspace.boundingBox(),
		inspector.boundingBox(),
	]);
	expect(workspaceBox).not.toBeNull();
	expect(canvasBox?.width ?? 0).toBeGreaterThanOrEqual(760);
	expect(inspectorBox?.height ?? 0).toBeGreaterThanOrEqual((workspaceBox?.height ?? 0) - 1);
	await expect(library).toBeHidden();
	await page.screenshot({
		path: path.join(EVIDENCE_DIR, "editor-data-workflow-fixed-768x900.png"),
		fullPage: true,
	});

	await page.getByRole("button", { name: "视图", exact: true }).click();
	await expect(page.getByRole("button", { name: "显示左栏", exact: true })).toBeVisible();

	const primarySave = page.getByTestId("analytics-screen-primary-action-button");
	await expect(primarySave).toBeHidden();
	const operationButton = page.getByRole("button", { name: "操作", exact: true });
	await expect(operationButton).toBeVisible();
	await operationButton.click();
	await expect(page.getByRole("button", { name: "保存", exact: true })).toBeVisible();

	const narrowMetrics = await page.evaluate(() => ({
		clientWidth: document.documentElement.clientWidth,
		scrollWidth: document.documentElement.scrollWidth,
	}));
	expect(narrowMetrics.scrollWidth).toBe(narrowMetrics.clientWidth);
	expect(pageErrors).toEqual([]);
	expect(requestFailures).toEqual([]);
	expect(consoleErrors).toEqual([]);
});

test("Chrome 95 opens library categories and search results directly", async ({ page }, testInfo) => {
	await installIdentity(page);
	await installEditorRoutes(page, () => {});
	await page.addInitScript(() => {
		localStorage.setItem("dts.analytics.screen.component-collapsed-categories.v1", JSON.stringify(["图表", "地图", "文本"]));
		localStorage.setItem("dts.analytics.screenDesigner.libraryPanelWidth", "260");
	});
	await page.goto(`/#/bi/screens/${SCREEN_ID}/edit`);
	await page.addStyleTag({
		content: '[data-testid="analytics-screen-library-panel"] .overflow-y-auto::-webkit-scrollbar { width: 17px; }',
	});
	const library = page.getByTestId("analytics-screen-library-panel");
	const categories = library.getByRole("navigation", { name: "组件分类" });
	const search = library.getByRole("textbox", { name: "搜索组件" });
	const more = library.getByRole("button", { name: "更多组件选项" });
	const chart = library.getByText("折线图", { exact: true });
	const map = library.getByText("区域地图", { exact: true });
	const titleCard = library.getByTestId("analytics-screen-library-item-title");
	await expect(categories.getByRole("button", { name: "图表", exact: true })).toHaveAttribute("aria-pressed", "true");
	await expect(library.getByRole("heading", { name: "折线与面积", exact: true })).toBeVisible();
	await expect(chart).toBeVisible();
	await expect(map).toHaveCount(0);
	await expect(page.getByTestId("analytics-screen-component-sales-chart").locator("canvas").first()).toBeVisible();
	await library.screenshot({ path: testInfo.outputPath("component-library-charts.png") });

	await categories.getByRole("button", { name: "全部组件" }).click();
	const chartGroup = library.locator(".component-library-group").getByRole("button", { name: "图表", exact: true });
	await chartGroup.click();
	const allChartsGrid = chartGroup.locator("..").locator(".component-library-preview-grid");
	const scrollbarWidth = await allChartsGrid.evaluate((grid) => {
		const scrollArea = grid.closest<HTMLElement>(".overflow-y-auto");
		return scrollArea ? scrollArea.offsetWidth - scrollArea.clientWidth : 0;
	});
	expect(scrollbarWidth).toBeGreaterThanOrEqual(15);
	await expect(allChartsGrid).toHaveCSS("grid-template-columns", /^[\d.]+px [\d.]+px$/);
	await library.screenshot({ path: testInfo.outputPath("component-library-all.png") });

	await categories.getByRole("button", { name: "地图", exact: true }).click();
	await expect(map).toBeVisible();
	await expect(chart).toHaveCount(0);
	await library.screenshot({ path: testInfo.outputPath("component-library-maps.png") });
	await categories.getByRole("button", { name: "文本", exact: true }).click();
	await expect(titleCard).toBeVisible();
	await search.fill("折线图");
	await expect(chart).toBeVisible();
	await expect(titleCard).toHaveCount(0);
	await search.clear();
	await expect(titleCard).toBeVisible();

	await titleCard.hover();
	await titleCard.getByRole("button", { name: "加入常用" }).click();
	await more.click();
	await page.getByRole("menuitem", { name: "常用组件" }).click();
	await expect(library.getByRole("heading", { name: "常用组件", exact: true })).toBeVisible();
	await expect(titleCard).toBeVisible();
	const canvas = page.getByTestId("analytics-screen-canvas");
	await expect(canvas.getByTestId("analytics-screen-component-sales-chart")).toBeVisible();
	await titleCard.dragTo(canvas, { targetPosition: { x: 200, y: 150 } });
	await expect(canvas.getByText("大屏标题", { exact: true })).toBeVisible();
	await more.click();
	await page.getByRole("menuitem", { name: "最近使用" }).click();
	await expect(titleCard).toBeVisible();

	await library.getByRole("button", { name: "组件", exact: true }).click();
	await categories.getByRole("button", { name: "全部组件" }).click();
	const mapGroup = library.locator(".component-library-group").getByRole("button", { name: "地图", exact: true });
	await expect(mapGroup).toHaveAttribute("aria-expanded", "false");
	await mapGroup.click();
	await expect(map).toBeVisible();

	await library.getByRole("button", { name: "素材库", exact: true }).click();
	await library.getByRole("button", { name: "我的素材", exact: true }).click();
	await expect(library.getByRole("combobox", { name: "素材类型", exact: true })).toBeVisible();
	await library.getByRole("button", { name: "区块库", exact: true }).click();
	await expect(library.getByRole("textbox", { name: "区块名称" })).toBeVisible();
});

test("Chrome 95 uses builtin materials and reuses a saved block on another screen", async ({ page }, testInfo) => {
	await installIdentity(page);
	await installEditorRoutes(page, () => {});
	const targetId = "block-target-e2e";
	await page.route(url => url.pathname === `/bi/api/screens/${targetId}`, route =>
		fulfillJson(route, { ...screen, id: targetId, name: "区块复用目标大屏", components: [] }));
	await page.route(`**/bi/api/screens/${targetId}/edit-lock**`, route =>
		fulfillJson(route, { active: true, mine: true, ownerId: "e2e", ownerName: "验收用户" }));
	let savedBlock: { id: string; templateVersion: number; name: string; components: unknown[] } | undefined;
	await page.route("**/bi/api/screen-templates**", async route => {
		const request = route.request();
		if (request.method() === "POST") {
			savedBlock = { ...request.postDataJSON(), id: "saved-block-e2e", templateVersion: 1 };
			return fulfillJson(route, savedBlock);
		}
		const params = new URL(request.url()).searchParams;
		return fulfillJson(route, params.get("category") === "designer-block" && params.get("visibility") === "personal" && savedBlock ? [savedBlock] : []);
	});

	await page.goto(`/#/bi/screens/${SCREEN_ID}/edit`);
	const library = page.getByTestId("analytics-screen-library-panel");
	const canvas = page.getByTestId("analytics-screen-canvas");
	const blocks = library.getByRole("button", { name: "区块库", exact: true });
	await blocks.click();
	await expect(library.getByText("暂无区块", { exact: true })).toBeVisible();
	await expect(library.getByText("先在画布选中组件，按住 Shift 可多选。")).toBeVisible();
	await expect(library.getByRole("textbox", { name: "区块名称" })).toHaveCount(0);
	await library.screenshot({ path: testInfo.outputPath("block-library-empty.png") });

	await library.getByRole("button", { name: "素材库", exact: true }).click();
	const iconCategories = library.getByRole("navigation", { name: "图标分类" });
	await expect(iconCategories.getByRole("button", { name: "箭头", exact: true })).toHaveAttribute("aria-pressed", "true");
	await library.getByRole("button", { name: "添加 向右箭头" }).click();
	await expect(canvas.getByRole("img", { name: "向右箭头" })).toBeVisible();
	await library.getByRole("button", { name: "内置素材", exact: true }).click();
	const categories = library.getByRole("navigation", { name: "素材分类" });
	await expect(categories.getByRole("button", { name: "箭头", exact: true })).toHaveAttribute("aria-pressed", "true");
	const arrow = library.getByRole("button", { name: "添加 向右箭头" });
	await expect.poll(() => arrow.locator("img").evaluate(image => (image as HTMLImageElement).naturalWidth)).toBeGreaterThan(0);
	await library.screenshot({ path: testInfo.outputPath("builtin-material-arrows.png") });
	await arrow.click();
	await expect(canvas.locator('img[src$="/arrow-right.png"]')).toBeVisible();

	const search = library.getByRole("textbox", { name: "搜索素材" });
	await search.fill("服务器");
	const server = library.getByRole("button", { name: "添加 服务器" });
	await expect(server).toBeVisible();
	await server.dragTo(canvas, { targetPosition: { x: 165, y: 210 } });
	await expect(canvas.locator('img[src$="/device-server.png"]')).toBeVisible();
	await search.clear();
	await categories.getByRole("button", { name: "背景", exact: true }).click();
	await library.getByRole("button", { name: "设为背景 深蓝网格" }).click();
	await expect(canvas).toHaveCSS("background-image", /dts-screen-materials\/background-grid\.png/);

	await canvas.locator('img[src$="/arrow-right.png"]').click();
	await canvas.locator('img[src$="/device-server.png"]').click({ modifiers: ["Shift"] });
	await blocks.click();
	await expect(library.getByText("已选 2 个组件")).toBeVisible();
	await library.getByRole("textbox", { name: "区块名称" }).fill("设备流向组合");
	await library.getByRole("button", { name: "将选区保存为区块" }).click();
	await expect(library.getByRole("status")).toHaveText("已保存「设备流向组合」");
	expect(savedBlock?.components).toHaveLength(2);

	await page.goto(`/#/bi/screens/${targetId}/edit`);
	await page.reload();
	await expect(page.getByText("区块复用目标大屏", { exact: true })).toBeVisible();
	await expect(canvas.locator('img[src$="/arrow-right.png"]')).toHaveCount(0);
	await blocks.click();
	await library.getByRole("button", { name: "设备流向组合", exact: true }).click();
	await expect(canvas.locator('img[src$="/arrow-right.png"]')).toBeVisible();
	await expect(canvas.locator('img[src$="/device-server.png"]')).toBeVisible();
});

test("Chrome 95 fills the preview and reveals controls only on demand", async ({ page }, testInfo) => {
	await installIdentity(page);
	await installEditorRoutes(page, () => {});
	await page.route((url) => url.pathname === `/bi/api/screens/${SCREEN_ID}`, (route) =>
		fulfillJson(route, {
			...screen,
			width: 1920,
			height: 1080,
			scaleMode: "fit",
			globalVariables: [{ key: "region", label: "区域", type: "string", defaultValue: "east" }],
			components: [
				{ ...screen.components[0], x: 80, y: 170, width: 1760, height: 840 },
				{
					id: "region-filter",
					name: "区域",
					type: "filter-select",
					x: 80,
					y: 40,
					width: 300,
					height: 75,
					zIndex: 2,
					locked: false,
					visible: true,
					config: {
						label: "区域", variableKey: "region",
						options: [{ label: "华东", value: "east" }, { label: "华南", value: "south" }],
					},
				},
			],
		}),
	);
	await page.setViewportSize({ width: 1912, height: 987 });
	const previewUrl = `/#/bi/screens/${SCREEN_ID}/preview?mode=draft`;
	await page.goto(previewUrl);
	const preview = page.getByTestId("analytics-screen-preview");
	const stage = preview.getByTestId("screen-scale-adapter-stage");
	const gear = preview.getByRole("button", { name: "预览控制面板" });
	const expectFullViewport = async (width: number, height: number) => {
		await expect(stage).toHaveAttribute("data-scale-mode", "stretch");
		await expect.poll(async () => {
			const { x, y, width: actualWidth, height: actualHeight } = (await stage.boundingBox())!;
			return Math.max(Math.abs(x), Math.abs(y), Math.abs(actualWidth - width), Math.abs(actualHeight - height));
		}).toBeLessThanOrEqual(1);
	};
	await expectFullViewport(1912, 987);
	await expect(gear).toHaveCSS("opacity", "0");
	await expect(gear).toHaveCSS("pointer-events", "none");
	await expect(preview.locator('[data-component-id="sales-chart"] canvas').first()).toBeVisible();
	await page.screenshot({ path: testInfo.outputPath("preview-full-viewport.png") });

	await page.setViewportSize({ width: 1440, height: 900 });
	await expectFullViewport(1440, 900);
	const filter = preview.locator('[data-component-id="region-filter"] select');
	await expect(filter).toHaveValue("east");
	await filter.click();
	await filter.press("End");
	await filter.press("Enter");
	await expect(filter).toHaveValue("south");

	await page.mouse.move(1438, 898);
	await expect(gear).toHaveCSS("opacity", "1");
	await gear.click();
	await expect(gear).toHaveAttribute("aria-expanded", "true");
	await preview.getByTestId("scale-mode-fit").click();
	await expect(stage).toHaveAttribute("data-scale-mode", "fit");
	await preview.getByTestId("terminal-preset-auto").click();
	await expectFullViewport(1440, 900);
	await page.mouse.move(700, 450);
	await expect(gear).toHaveAttribute("aria-expanded", "false");
	await expect(gear).toHaveCSS("opacity", "0");

	await filter.focus();
	await page.keyboard.press("Tab");
	await expect(gear).toBeFocused();
	await expect(gear).toHaveCSS("opacity", "1");
	await gear.press("Enter");
	await expect(gear).toHaveAttribute("aria-expanded", "true");
	await page.keyboard.press("Escape");
	await expect(gear).toHaveAttribute("aria-expanded", "false");

	await page.goto(`${previewUrl}&embed=1&scaleMode=fit`);
	await expect(stage).toHaveAttribute("data-scale-mode", "fit");
	await expect(gear).toHaveCount(0);
});

test("Chrome 95 fills the canvas viewport height and can fit the complete screen", async ({ page }, testInfo) => {
	await installIdentity(page);
	await installEditorRoutes(page, () => {});
	await page.route((url) => url.pathname === `/bi/api/screens/${SCREEN_ID}`, (route) =>
		fulfillJson(route, {
			...screen,
			width: 1920,
			height: 1080,
			components: [
				{ ...screen.components[0], width: 1400, height: 920 },
				{
					id: "right-edge",
					name: "画布右侧",
					type: "title",
					x: 1700,
					y: 920,
					width: 180,
					height: 80,
					zIndex: 2,
					locked: false,
					visible: true,
					config: { text: "画布右侧", fontSize: 28, color: "#ffffff" },
				},
			],
		}),
	);
	await page.setViewportSize({ width: 1893, height: 957 });
	await page.goto(`/#/bi/screens/${SCREEN_ID}/edit`);
	const editor = page.getByTestId("analytics-screen-designer");
	const viewport = editor.getByTestId("canvas-scroll-area");
	const canvas = editor.getByTestId("analytics-screen-canvas");
	const zoom = editor.getByLabel("画布缩放");
	const readLayout = () => viewport.evaluate((element) => {
		const design = element.querySelector('[data-testid="analytics-screen-canvas"]')!.getBoundingClientRect();
		const viewportTop = element.getBoundingClientRect().top;
		return {
			topGap: design.top - viewportTop,
			bottomGap: viewportTop + element.clientHeight - design.bottom,
			ratio: design.width / design.height,
			horizontalOverflow: element.scrollWidth - element.clientWidth,
		};
	});
	await expect(canvas).toBeVisible();
	await expect(editor.getByTestId("canvas-selection-bounds")).toHaveText("画布 1920 × 1080");
	await expect(zoom).toHaveValue("fill-height");
	await expect.poll(async () => {
		const { topGap, bottomGap } = await readLayout();
		return Math.max(Math.abs(topGap), Math.abs(bottomGap));
	}).toBeLessThanOrEqual(3);
	const filled = await readLayout();
	expect(filled.ratio).toBeCloseTo(1920 / 1080, 3);
	expect(filled.horizontalOverflow).toBeGreaterThan(0);
	await expect(editor.getByTestId("analytics-screen-component-sales-chart").locator("canvas").first()).toBeVisible();
	await page.screenshot({ path: testInfo.outputPath("canvas-fill-height.png") });

	await viewport.evaluate((element) => { element.scrollLeft = element.scrollWidth; });
	await editor.getByTestId("analytics-screen-component-right-edge").click();
	await expect(editor.getByTestId("canvas-selection-bounds")).toContainText("X 1700");

	await page.setViewportSize({ width: 390, height: 844 });
	await expect(zoom).toHaveValue("100");
	await expect.poll(async () => (await readLayout()).horizontalOverflow).toBe(0);
	await page.setViewportSize({ width: 1893, height: 957 });
	await expect(zoom).toHaveValue("fill-height");

	await editor.getByRole("button", { name: "适配窗口" }).click();
	await expect(zoom).toHaveValue("100");
	await expect.poll(async () => (await readLayout()).horizontalOverflow).toBe(0);
	await page.screenshot({ path: testInfo.outputPath("canvas-fit-window.png") });
	await zoom.selectOption("fill-height");
	await expect.poll(async () => (await readLayout()).horizontalOverflow).toBeGreaterThan(0);
});

test("Chrome 95 keeps draft actions, downloads and import records discoverable", async ({ browser, page }, testInfo) => {
	expect(browser.version()).toContain("95.0.4638.0");
	await installIdentity(page);
	await installEditorRoutes(page, () => {});
	const screenPath = `/bi/api/screens/${SCREEN_ID}`;
	const first = {
		...screen.components[0], type: "title", height: 80, width: 300,
		config: { text: "第一个标题", fontSize: 28, color: "#ffffff" }, dataSource: undefined,
	};
	const second = { ...first, id: "second-chart", name: "第二个标题", x: 620, y: 180, width: 150 };
	let draft = { ...screen, components: [first, second] } as Record<string, unknown>;
	const requestMethods: string[] = [];
	const pageErrors: string[] = [];
	page.on("pageerror", (error) => pageErrors.push(error.message));
	await page.route(`**${screenPath}**`, (route) => {
		const request = route.request();
		const url = new URL(request.url());
		if (url.pathname === screenPath) {
			if (request.method() === "PUT") {
				draft = { ...draft, ...request.postDataJSON(), name: "已保存的编辑器测试草稿" };
				requestMethods.push("PUT");
			}
			return fulfillJson(route, draft);
		}
		if (url.pathname === `${screenPath}/versions`) {
			requestMethods.push("versions");
			return fulfillJson(route, []);
		}
		if (url.pathname === `${screenPath}/imports`) {
			requestMethods.push("imports");
			return fulfillJson(route, { items: [], total: 0 });
		}
		return route.fallback();
	});

	await page.goto(`/#/bi/screens/${SCREEN_ID}/edit`);
	const editor = page.getByTestId("analytics-screen-designer");
	await expect(editor.getByText(screen.name, { exact: true })).toBeVisible();
	const toolbar = editor.getByRole("toolbar", { name: "画布工具条" });
	const more = editor.getByRole("button", { name: "更多", exact: true });
	const preview = editor.getByRole("button", { name: "预览草稿", exact: true });
	const save = editor.getByRole("button", { name: "保存草稿", exact: true });
	const publish = editor.getByRole("button", { name: "发布", exact: true });
	const pages = editor.getByRole("region", { name: "页面管理" });
	const zoom = editor.getByLabel("画布缩放");
	const fit = editor.getByRole("button", { name: "适配窗口" });
	for (const action of [preview, save, publish, more]) await expect(action).toBeVisible();
	await expect(toolbar.getByLabel("对齐与分布")).toHaveCount(0);
	const undoBox = (await toolbar.getByRole("button", { name: "撤销", exact: true }).boundingBox())!;
	const previewBox = (await preview.boundingBox())!;
	expect(Math.abs(undoBox.y + undoBox.height / 2 - previewBox.y - previewBox.height / 2)).toBeLessThan(2);
	const addPageBox = (await pages.getByRole("button", { name: "添加页面" }).boundingBox())!;
	const zoomBox = (await zoom.boundingBox())!;
	expect(Math.abs(addPageBox.y + addPageBox.height / 2 - zoomBox.y - zoomBox.height / 2)).toBeLessThan(2);
	const navigator = editor.getByRole("button", { name: "缩略导航", exact: true });
	await navigator.click();
	await expect(editor.getByRole("group", { name: /缩略导航，点击定位/ })).toBeInViewport();
	await navigator.click();

	await more.click();
	await editor.getByRole("button", { name: "导入新版到当前草稿…" }).click();
	const merge = page.getByRole("dialog").filter({ has: page.getByRole("button", { name: "选择新版文件" }) });
	await expect(merge).toBeVisible();
	await merge.getByRole("button", { name: "Close" }).click();
	await expect(merge).toBeHidden();
	await more.click();
	const download = editor.getByRole("button", { name: "下载图片或 PDF…" });
	await download.click();
	const downloadDialog = page.getByRole("dialog", { name: "下载图片或 PDF" });
	await expect(downloadDialog.getByRole("button", { name: "下载 PNG" })).toBeVisible();
	await expect(downloadDialog.getByRole("button", { name: "下载 PDF" })).toBeVisible();
	await downloadDialog.getByLabel("下载设备").selectOption("tablet");
	await expect(downloadDialog.getByLabel("下载设备")).toHaveValue("tablet");
	await downloadDialog.getByRole("button", { name: "Close" }).click();
	await expect(downloadDialog).toBeHidden();

	await more.click();
	await editor.getByRole("button", { name: "导入记录", exact: true }).click();
	const history = editor.getByRole("dialog", { name: "版本历史与导入记录" });
	await expect(history.getByText(/这张大屏没有导入记录/)).toBeVisible();
	expect(requestMethods).toEqual(["imports"]);
	await history.getByRole("button", { name: "发布版本", exact: true }).click();
	await expect(history.getByText("暂无版本记录")).toBeVisible();
	expect(requestMethods).toEqual(["imports", "versions"]);
	await history.getByRole("button", { name: "✕", exact: true }).click();

	await fit.click();
	const firstComponent = page.getByTestId("analytics-screen-component-sales-chart");
	const secondComponent = page.getByTestId("analytics-screen-component-second-chart");
	await firstComponent.click();
	await secondComponent.click({ modifiers: ["Shift"] });
	await expect(toolbar.getByLabel("对齐与分布")).toBeVisible();
	await expect(toolbar.getByRole("button", { name: "解组", exact: true })).toHaveCount(0);
	await toolbar.getByRole("button", { name: "编组", exact: true }).click();
	await expect(toolbar.getByRole("button", { name: "解组", exact: true })).toBeVisible();
	await toolbar.getByRole("button", { name: "解组", exact: true }).click();
	await toolbar.getByLabel("对齐与分布").selectOption("top");
	await expect(secondComponent).toHaveCSS("top", "60px");

	const previewRoute = `**${screenPath}?mode=draft**`;
	await page.context().route(previewRoute, (route) => fulfillJson(route, draft));
	page.once("dialog", (dialog) => dialog.accept());
	const [popup] = await Promise.all([page.waitForEvent("popup"), preview.click()]);
	await expect(popup).toHaveURL(/\/preview\?mode=draft$/);
	await popup.close();
	expect(requestMethods).toContain("PUT");
	await page.screenshot({ path: testInfo.outputPath("editor-toolbar-1366.png") });

	await page.setViewportSize({ width: 390, height: 844 });
	const back = await editor.getByRole("button", { name: "← 返回", exact: true }).boundingBox();
	const previewPosition = await preview.boundingBox();
	expect(back!.y + back!.height).toBeLessThanOrEqual(previewPosition!.y);
	await expect(editor.getByText("已保存的编辑器测试草稿", { exact: true })).toBeVisible();
	for (const action of [preview, save, publish, more]) {
		const rect = await action.boundingBox();
		expect(rect).not.toBeNull();
		expect(rect!.x).toBeGreaterThanOrEqual(0);
		expect(rect!.x + rect!.width).toBeLessThanOrEqual(390);
	}
	await more.click();
	await editor.getByRole("button", { name: "画布偏好", exact: true }).filter({ visible: true }).first().click();
	const preferences = page.getByRole("dialog", { name: "画布偏好" });
	await expect(preferences.getByRole("checkbox", { name: "显示网格" })).toBeVisible();
	await preferences.getByRole("button", { name: "隐藏属性栏" }).click();
	await preferences.getByRole("button", { name: "聚焦画布" }).click();
	await preferences.getByRole("checkbox", { name: "显示网格" }).uncheck();
	await preferences.getByRole("button", { name: /^应\s*用$/ }).click();
	await expect(editor.locator(".canvas-grid")).toHaveCount(0);
	await expect(preferences).toBeHidden();
	await expect(editor.getByTestId("analytics-screen-inspector-panel")).toHaveCount(0);
	await expect(editor.getByTestId("analytics-screen-library-panel")).toHaveCount(0);
	await expect(fit).toBeInViewport();
	await zoom.selectOption("125");
	await fit.click();
	await expect(zoom).toHaveValue("100");
	await page.screenshot({ path: testInfo.outputPath("editor-toolbar-390.png") });
	await navigator.click();
	await expect(editor.getByRole("group", { name: /缩略导航，点击定位/ })).toBeInViewport();
	await navigator.click();
	await more.click();
	await editor.getByRole("button", { name: "画布偏好", exact: true }).filter({ visible: true }).first().click();
	await preferences.getByRole("button", { name: "恢复默认" }).click();
	await expect(preferences.getByRole("checkbox", { name: "显示网格" })).toBeChecked();
	await preferences.getByRole("button", { name: /^应\s*用$/ }).click();
	await expect(editor.locator(".canvas-grid")).toHaveCount(1);
	await page.setViewportSize({ width: 1366, height: 768 });
	const firstPage = pages.getByRole("button", { name: "页面 1", exact: true });
	await firstPage.click({ button: "right" });
	const duplicate = page.getByRole("menuitem", { name: "复制页面" });
	await expect(duplicate).toBeInViewport();
	await duplicate.click();
	const copiedPage = pages.getByRole("button", { name: /页面 1.*副本/ });
	await expect(copiedPage).toHaveAttribute("aria-current", "page");
	await copiedPage.dblclick();
	await pages.getByRole("textbox", { name: "页面名称" }).fill("第二页");
	await pages.getByRole("textbox", { name: "页面名称" }).press("Enter");
	await expect(pages.getByRole("button", { name: "第二页" })).toBeVisible();
	await firstPage.click();
	await expect(firstPage).toHaveAttribute("aria-current", "page");
	expect(pageErrors).toEqual([]);
});

test("Chrome 95 keeps the shared canvas toolbar usable in the block editor", async ({ browser, page }) => {
	expect(browser.version()).toContain("95.0.4638.0");
	await installIdentity(page);
	await installEditorRoutes(page, () => {});
	const block = { ...screen, id: "test-block", name: "验收区块", category: "designer-block", visibilityScope: "personal" };
	await page.route("**/bi/api/screen-templates?*", (route) =>
		fulfillJson(route, new URL(route.request().url()).searchParams.get("visibility") === "personal" ? [block] : []));
	await page.route("**/bi/api/screen-templates/test-block", (route) => fulfillJson(route, block));

	await page.goto(`/#/bi/screens/${SCREEN_ID}/edit`);
	await page.getByRole("button", { name: "区块库", exact: true }).click();
	await page.getByRole("button", { name: "管理区块 验收区块" }).click();
	await page.getByRole("button", { name: "编辑区块", exact: true }).click();
	const blockDialog = page.getByRole("dialog", { name: "编辑区块 · 验收区块" });
	const toolbar = blockDialog.getByRole("toolbar", { name: "画布工具条" });
	await expect(toolbar.getByRole("button", { name: "撤销", exact: true })).toBeVisible();
	await toolbar.getByLabel("画布缩放").selectOption("50");
	await expect(toolbar.getByLabel("画布缩放")).toHaveValue("50");
	await toolbar.getByRole("button", { name: "适配窗口" }).click();
	await expect(toolbar.getByLabel("画布缩放")).toHaveValue("100");
	await expect(blockDialog.getByTestId("analytics-screen-component-sales-chart")).toBeVisible();
});

test("Chrome 95 edits vector icons, hover hints, aspect lock, global variables and component data apart", async ({ page }, testInfo) => {
	const pageErrors: string[] = [];
	page.on("pageerror", (error) => pageErrors.push(error.message));
	await installIdentity(page);
	await installEditorRoutes(page, () => {});
	await page.goto(`/#/bi/screens/${SCREEN_ID}/edit`);
	const library = page.getByTestId("analytics-screen-library-panel");
	const canvas = page.getByTestId("analytics-screen-canvas");
	const inspector = page.getByTestId("analytics-screen-inspector-panel");
	const tab = (name: string) => inspector.locator(".designer-right-panel-tab", { hasText: name });

	// 1. 素材库：矢量图标按分类浏览、搜索后添加
	await library.getByRole("button", { name: "素材库", exact: true }).click();
	await expect(library.getByRole("navigation", { name: "图标分类" }).getByRole("button", { name: "设备", exact: true })).toBeVisible();
	await library.getByRole("textbox", { name: "搜索素材" }).fill("服务器");
	await library.getByRole("button", { name: "添加 服务器" }).click();
	await expect(canvas.getByRole("img", { name: "服务器" })).toBeVisible();
	await library.screenshot({ path: testInfo.outputPath("icon-library.png") });

	// 3. 单组件配置：更换图标、锁定宽高比、鼠标与提示框
	await tab("样式").click();
	await inspector.getByRole("button", { name: "更换图标" }).click();
	const picker = page.getByRole("dialog", { name: "选择图标" });
	await picker.getByRole("textbox", { name: "搜索图标" }).fill("数据库");
	await picker.getByRole("button", { name: "数据库", exact: true }).click();
	await expect(canvas.getByRole("img", { name: "数据库" })).toBeVisible();
	await inspector.getByRole("checkbox", { name: /锁定宽高比/ }).check();
	const width = inspector.locator(".property-row", { hasText: "宽度" }).locator("input");
	const height = inspector.locator(".property-row", { hasText: "高度" }).locator("input");
	await width.fill("128");
	await expect(height).toHaveValue("128");
	await inspector.getByLabel("鼠标样式").selectOption("pointer");
	await inspector.getByRole("checkbox", { name: "悬停时显示提示框" }).check();
	await inspector.getByLabel("提示内容").fill("{{region}} 数据库状态");
	await expect(inspector.getByTestId("analytics-screen-hover-config")).toBeVisible();
	await inspector.screenshot({ path: testInfo.outputPath("icon-style-panel.png") });
	await tab("数据").click();
	await expect(inspector.getByTestId("analytics-screen-component-data")).toHaveCount(0);

	// 4. 数据与显示分离：仪表盘的“当前值”只在数据页签
	await library.getByRole("button", { name: "组件", exact: true }).click();
	await library.getByRole("textbox", { name: "搜索组件" }).fill("仪表盘");
	await library.getByTestId("analytics-screen-library-item-gauge-chart").first().dragTo(canvas, { targetPosition: { x: 120, y: 120 } });
	await tab("样式").click();
	await expect(inspector.getByText("仪表盘样式", { exact: true })).toBeVisible();
	await expect(inspector.getByText("当前值", { exact: true })).toHaveCount(0);
	await tab("数据").click();
	const componentData = inspector.getByTestId("analytics-screen-component-data");
	await expect(componentData.getByText("当前值", { exact: true })).toBeVisible();
	await inspector.screenshot({ path: testInfo.outputPath("gauge-data-tab.png") });

	// 2. 全局变量：画布设置中直接维护，并显示引用情况
	const canvasBox = await canvas.boundingBox();
	if (!canvasBox) throw new Error("canvas is not rendered");
	await canvas.click({ position: { x: canvasBox.width - 6, y: canvasBox.height - 6 } });
	await expect(inspector.getByRole("heading", { name: "画布设置" })).toBeVisible();
	await tab("样式").click();
	const variables = inspector.getByTestId("analytics-screen-global-variables");
	await expect(variables.getByText("组件使用了未登记的变量：region", { exact: false })).toBeVisible();
	await variables.getByRole("button", { name: "一键登记" }).click();
	const row = variables.getByTestId("analytics-screen-global-variable-row");
	await expect(row.getByLabel("变量Key")).toHaveValue("region");
	await expect(row.getByText("被 1 个组件引用")).toBeVisible();
	await variables.getByRole("button", { name: "+ 添加" }).click();
	await expect(row).toHaveCount(2);
	await expect(row.nth(1).getByText("未被引用")).toBeVisible();
	await variables.screenshot({ path: testInfo.outputPath("canvas-global-variables.png") });
	expect(pageErrors).toEqual([]);
});
