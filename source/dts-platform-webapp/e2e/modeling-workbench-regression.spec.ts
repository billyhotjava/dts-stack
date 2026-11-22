import { existsSync, readFileSync } from "node:fs";
import { expect, type Page, test } from "@playwright/test";
import { installSprint79ProductionReadOnlyBarrier } from "./support/sprint79ProductionReadOnly";

type SeedNode = {
	key: string;
	path: string;
	titleKey: string;
	title: string;
	icon?: string;
	externalLink?: string;
	children?: SeedNode[];
};

type StoredAuthState = {
	cookies?: Array<{
		name: string;
		value: string;
		httpOnly?: boolean;
		expires?: number;
	}>;
	origins?: Array<{
		localStorage?: Array<{ name: string; value: string }>;
	}>;
};

type StoredUserStore = {
	state?: Record<string, unknown> & { userToken?: Record<string, unknown> };
};

const seed = JSON.parse(
	readFileSync(
		new URL("../../dts-admin/src/main/resources/config/data/portal-menu-seed.json", import.meta.url),
		"utf8",
	),
) as { portalNavSections: SeedNode[] };

const authStateUrl = new URL("./.auth/user.json", import.meta.url);
const storedAuth = existsSync(authStateUrl)
	? (JSON.parse(readFileSync(authStateUrl, "utf8")) as StoredAuthState)
	: ({ cookies: [], origins: [] } satisfies StoredAuthState);
const CONTROLLED_DATE_MODEL_ID = "10000000-0000-0000-0000-000000000001";
const CONTROLLED_PLAN_ID = "20000000-0000-0000-0000-000000000001";
const CONTROLLED_DOMAIN_ID = "30000000-0000-0000-0000-000000000001";
const CONTROLLED_DEFINITION_ID = "40000000-0000-0000-0000-000000000001";
const controlledDateModel = {
	contractVersion: 2,
	id: CONTROLLED_DATE_MODEL_ID,
	planId: CONTROLLED_PLAN_ID,
	domainId: CONTROLLED_DOMAIN_ID,
	modelType: "DIMENSION",
	layer: "DWD",
	warehouseLayerCode: "DWD",
	name: "日期维度表",
	description: "统一日期、月份、周和工作日口径。",
	implementationMode: "DESIGNER_GENERATED",
	materialization: "table",
	businessActivityRef: null,
	consumptionScenario: null,
	grain: { statement: "一个自然日一行", keys: ["date_key"] },
	factShape: null,
	timeSemantics: null,
	generationStrategy: { type: "DATE_DIMENSION", reference: null },
	dimensionProfile: { dimensionCode: "DATE", hierarchies: [], scdPolicy: { type: "TYPE1" }, reuseScope: "TENANT" },
	dimensionDefinitionRef: { dimensionDefinitionId: CONTROLLED_DEFINITION_ID, revision: 1 },
	status: "DRAFT",
	revision: 2,
	checksum: "a".repeat(64),
	createdAt: "2026-08-09T00:00:00Z",
	updatedAt: "2026-08-09T00:00:00Z",
	compatibilityMode: "CANONICAL",
	legacyRefs: null,
	dataMartId: null,
	variantCode: null,
	implementationPolicy: null,
	fields: [
		{ name: "date_key", displayName: "日期ID", dataType: "varchar", nullable: false, role: "KEY" },
		{ name: "full_date", displayName: "日期", dataType: "date", nullable: false, role: "TIME" },
	],
	sourceRefs: [],
	dependsOn: [],
	dimensionRefs: [],
	metricRefs: [],
	standardBindings: [],
};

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
	return seed.portalNavSections.map((node) => mapNode(node, node.key));
}

async function installLocalAuthenticatedState(page: Page) {
	const baseURL = new URL(process.env.E2E_BASE_URL || "http://127.0.0.1:4182");
	const entries = storedAuth.origins?.flatMap((origin) => origin.localStorage || []) || [];
	const userStoreEntry = entries.find((entry) => entry.name === "dts.platform.userStore");
	if (!userStoreEntry || !storedAuth.cookies?.length) {
		throw new Error("e2e/.auth/user.json must contain an authenticated user store and portal session cookies");
	}
	const now = Date.now();
	const userStore = JSON.parse(userStoreEntry.value) as StoredUserStore;
	userStore.state = {
		...(userStore.state || {}),
		userToken: {
			...(userStore.state?.userToken || {}),
			authenticated: true,
			tokenExpiresAt: now + 60 * 60 * 1000,
		},
	};
	const localEntries = entries.map((entry) =>
		entry.name === "dts.platform.userStore"
			? { ...entry, value: JSON.stringify(userStore) }
			: entry.name.startsWith("dts.platform.session.")
				? { ...entry, value: String(now) }
				: entry,
	);
	await page.context().addCookies(
		storedAuth.cookies.map((cookie) => ({
			name: cookie.name,
			value: cookie.value,
			url: baseURL.origin,
			httpOnly: cookie.httpOnly === true,
			secure: false,
			sameSite: "Lax" as const,
			expires: cookie.expires && cookie.expires * 1000 > now ? cookie.expires : -1,
		})),
	);
	await page.addInitScript((storageEntries) => {
		for (const entry of storageEntries) window.localStorage.setItem(entry.name, entry.value);
	}, localEntries);
}

async function installMockAuthenticatedState(page: Page) {
	await page.addInitScript(() => {
		const now = String(Date.now());
		localStorage.setItem(
			"dts.platform.userStore",
			JSON.stringify({
				state: {
					userInfo: {
						username: "modeling-release-reviewer",
						fullName: "建模发布验收员",
						roles: ["ROLE_OP_ADMIN"],
						permissions: ["modeling.manage"],
						enabled: true,
					},
					userToken: { accessToken: "modeling-release-mock-token" },
				},
				version: 0,
			}),
		);
		localStorage.setItem("dts.platform.session.loginTs", now);
		localStorage.setItem("dts.platform.session.lastActivity", now);
	});
}

async function installPlatformReadProxy(page: Page) {
	const platformHost = process.env.E2E_PLATFORM_HOST?.trim();
	if (!platformHost) throw new Error("E2E_PLATFORM_HOST is required for the local read-only regression");
	await page.route(
		(url) => url.pathname.startsWith("/api/"),
		async (route) => {
			const request = route.request();
			const pathname = new URL(request.url()).pathname;
			if (!new Set(["GET", "HEAD", "OPTIONS"]).has(request.method()) && pathname !== "/api/workbench/audit") {
				await route.fallback();
				return;
			}
			const upstream = new URL(request.url());
			upstream.protocol = "https:";
			upstream.hostname = "127.0.0.1";
			upstream.port = "";
			const response = await route.fetch({
				url: upstream.toString(),
				headers: { ...request.headers(), host: platformHost },
			});
			await route.fulfill({ response });
		},
	);
}

async function installControlledMaterializationProxy(page: Page) {
	const writeSequence: string[] = [];
	const unexpectedReads: string[] = [];
	const unexpectedWrites: string[] = [];
	const compileHeaders: Array<{ model: string; implementation: string }> = [];
	const now = "2026-08-09T00:00:00Z";
	const candidateId = "50000000-0000-0000-0000-000000000001";
	let currentCandidate: Record<string, unknown> | null = null;
	await page.route(
		(url) => url.pathname.startsWith("/api/"),
		async (route) => {
			const request = route.request();
			const url = new URL(request.url());
			const { pathname } = url;
			const method = request.method();
			const fulfill = (data: unknown) =>
				route.fulfill({
					status: 200,
					contentType: "application/json",
					body: JSON.stringify({ status: 200, data, message: "OK" }),
				});

			if (pathname === "/api/menu/tree" && method === "GET") {
				await fulfill(menuTree());
				return;
			}
			if (pathname === "/api/session/status" && method === "GET") {
				await fulfill({ authenticated: true, remainingSeconds: 3600 });
				return;
			}
			if (pathname === "/api/keycloak/auth/refresh" && method === "POST") {
				await fulfill({ authenticated: true, expiresIn: 3600, portalExpiresIn: 3600 });
				return;
			}
			if (pathname === "/api/modeling/model-specs" && method === "GET") {
				await fulfill([controlledDateModel]);
				return;
			}
			if (pathname === `/api/modeling/model-specs/${CONTROLLED_DATE_MODEL_ID}` && method === "GET") {
				await fulfill(controlledDateModel);
				return;
			}
			if (pathname === "/api/catalog/domains/tree" && method === "GET") {
				await fulfill([
					{ id: CONTROLLED_DOMAIN_ID, key: "RND_PROJECT", code: "RND_PROJECT", name: "研发项目治理域", children: [] },
				]);
				return;
			}
			if (pathname === "/api/catalog/domains" && method === "GET") {
				await fulfill({
					content: [{ id: CONTROLLED_DOMAIN_ID, code: "RND_PROJECT", name: "研发项目治理域" }],
					totalElements: 1,
				});
				return;
			}
			if (pathname === "/api/modeling/dimension-definitions" && method === "GET") {
				await fulfill([
					{
						id: CONTROLLED_DEFINITION_ID,
						systemCode: "dim_date",
						domainId: CONTROLLED_DOMAIN_ID,
						name: "日期",
						definition: "统一自然日期定义。",
						ownerId: "controlled-owner",
						reuseScope: "TENANT",
						hierarchies: [],
						scopeType: "DOMAIN",
						dataMartId: null,
						attributes: [],
						status: "CURRENT",
						revision: 1,
						checksum: "b".repeat(64),
						usageCount: 1,
						createdAt: now,
						updatedAt: now,
					},
				]);
				return;
			}
			if (pathname === "/api/modeling/metadata-standards" && method === "GET") {
				await fulfill({ content: [] });
				return;
			}
			if (pathname === "/api/modeling/warehouse-layers" && method === "GET") {
				await fulfill([
					{
						code: "DWD",
						name: "明细数据层",
						systemLayerCode: "DWD",
						layerGroup: "COMMON",
						modelTypes: ["DIMENSION", "FACT"],
						kind: "DETAIL",
						responsibility: "公共明细与维度",
						namingPrefixes: ["dim_", "dwd_"],
						optional: false,
						builtin: true,
						deletable: false,
						disabledReason: null,
					},
				]);
				return;
			}
			if (pathname === `/api/modeling/model-specs/${CONTROLLED_DATE_MODEL_ID}/representations` && method === "GET") {
				const technical = url.searchParams.get("representationScope") === "TECHNICAL";
				await fulfill({
					modelSpecId: CONTROLLED_DATE_MODEL_ID,
					modelRevision: 2,
					modelChecksum: controlledDateModel.checksum,
					implementationRevision: 1,
					implementationChecksum: "c".repeat(64),
					ownershipMode: technical ? "DBT_MANAGED" : "DESIGNER_GENERATED",
					representationScope: technical ? "TECHNICAL" : "BUSINESS",
					visualizationCapability: technical ? "TECHNICAL_DBT_EDIT" : "BUSINESS_VISUAL_EDIT",
					capabilityReasons: [],
					visibleSections: [],
					allowedActions: technical ? ["OPEN_ADVANCED_DBT"] : [],
					logicalModel: {},
					dependencyProjection: [],
					runtimeObservation: { driftStatus: "UNAVAILABLE", verified: false, relationExists: false },
					previewCapability: { available: false, reasons: [] },
					physicalPreview: null,
					driftStatus: "UNAVAILABLE",
					technicalImplementation: null,
					etag: '"controlled-representation"',
				});
				return;
			}
			const lifecycleMatch = pathname.match(/^\/api\/modeling\/model-specs\/([^/]+)\/lifecycle$/);
			if (lifecycleMatch && method === "GET") {
				const modelSpecId = decodeURIComponent(lifecycleMatch[1]);
				await fulfill({
					implementation: {
						id: "40000000-0000-0000-0000-000000000001",
						modelSpecId,
						planId: CONTROLLED_PLAN_ID,
						revision: 2,
						modelChecksum: controlledDateModel.checksum,
						ownership: "DESIGNER_GENERATED",
						projectKey: "system-managed",
						dbtUniqueId: `model.${modelSpecId}`,
						status: "ACTIVE",
						implementationRevision: 1,
						implementationChecksum: "controlled-implementation-checksum",
						inputMode: "GENERATED",
						inputs: [{ generatorType: "DATE_DIMENSION", config: {} }],
						fieldMappings: [],
						settings: { targetPhysicalName: "dim_date", loadStrategy: "FULL", partitionFields: [] },
						materialization: "table",
					},
					artifacts: [],
					events: [],
				});
				return;
			}
			const workspaceMatch = pathname.match(/^\/api\/modeling\/plans\/([^/]+)\/release-candidates\/workspace$/);
			if (workspaceMatch && method === "GET") {
				await fulfill({
					planId: decodeURIComponent(workspaceMatch[1]),
					state: currentCandidate ? "READY" : "EMPTY",
					candidate: currentCandidate,
					evidence: [],
					entryEvidence: [],
					primaryBlocker: null,
					allowedActions: currentCandidate
						? currentCandidate.status === "BUILT"
							? ["RUN_QUALITY"]
							: []
						: ["CREATE_CANDIDATE"],
					etag: null,
				});
				return;
			}
			const compileMatch = pathname.match(/^\/api\/modeling\/model-specs\/([^/]+)\/lifecycle\/compile$/);
			if (compileMatch && method === "POST") {
				writeSequence.push("compile");
				compileHeaders.push({
					model: request.headers()["if-match"] || "",
					implementation: request.headers()["if-match-implementation"] || "",
				});
				await fulfill({ implementation: {}, event: {}, artifacts: [{ status: "COMPILED", artifactType: "SQL" }] });
				return;
			}
			const createMatch = pathname.match(/^\/api\/modeling\/plans\/([^/]+)\/release-candidates$/);
			if (createMatch && method === "POST") {
				writeSequence.push("create-candidate");
				const planId = decodeURIComponent(createMatch[1]);
				const body = request.postDataJSON() as { environment?: string; entries?: Array<{ modelSpecId: string }> };
				currentCandidate = {
					id: candidateId,
					tenantId: "controlled-tenant",
					planId,
					environment: body.environment || "dev",
					status: "DRAFT",
					version: 1,
					audit: { createdBy: "controlled-e2e", createdAt: now },
					lastModifiedBy: "controlled-e2e",
					lastModifiedAt: now,
					entries: (body.entries || []).map((entry, index) => ({
						id: `entry-${index + 1}`,
						tenantId: "controlled-tenant",
						candidateId,
						planId,
						modelSpecId: entry.modelSpecId,
						revision: 2,
						checksum: controlledDateModel.checksum,
						implementationMode: "DESIGNER_GENERATED",
						status: "DRAFT",
						sortOrder: index,
					})),
					origin: "BATCH_WORKBENCH",
				};
				await fulfill({
					candidate: currentCandidate,
					replayed: false,
					driftReasons: [],
					allowedActions: ["START_BUILD"],
				});
				return;
			}
			if (pathname.endsWith(`/release-candidates/${candidateId}/lock`) && method === "POST") {
				writeSequence.push("lock-candidate");
				currentCandidate = {
					...(currentCandidate || {}),
					status: "BUILT",
					version: 2,
				};
				await fulfill({
					candidate: currentCandidate,
					replayed: false,
					driftReasons: [],
					allowedActions: ["RUN_QUALITY"],
				});
				return;
			}
			if (pathname.endsWith(`/release-candidates/${candidateId}/quality`) && method === "POST") {
				writeSequence.push("run-quality");
				currentCandidate = {
					...(currentCandidate || {}),
					status: "QUALITY_RUNNING",
					version: 3,
				};
				await fulfill({
					candidate: currentCandidate,
					replayed: false,
					driftReasons: [],
					allowedActions: [],
				});
				return;
			}
			if (pathname === "/api/workbench/audit" && method === "POST") {
				await fulfill(null);
				return;
			}
			if (new Set(["GET", "HEAD", "OPTIONS"]).has(method)) {
				unexpectedReads.push(`${method} ${pathname}`);
				await fulfill([]);
				return;
			}
			unexpectedWrites.push(`${method} ${pathname}`);
			await route.fulfill({ status: 405, contentType: "application/json", body: '{"status":405,"message":"blocked"}' });
		},
	);
	return { compileHeaders, unexpectedReads, unexpectedWrites, writeSequence };
}

test("opens a draft from list management without reloading the workbench catalog", async ({ page }) => {
	test.setTimeout(90_000);
	await page.setViewportSize({ width: 1366, height: 768 });
	await installLocalAuthenticatedState(page);
	const failures = await installSprint79ProductionReadOnlyBarrier(page);
	await installPlatformReadProxy(page);
	await page.route(/\/api\/menu\/tree(?:\?.*)?$/, (route) =>
		route.fulfill({
			status: 200,
			contentType: "application/json",
			body: JSON.stringify({ status: 200, data: menuTree(), message: "OK" }),
		}),
	);
	const consoleErrors: string[] = [];
	const requests: Array<{ method: string; pathname: string; resourceType: string }> = [];
	page.on("console", (message) => {
		if (message.type() === "error") consoleErrors.push(message.text());
	});
	page.on("request", (request) => {
		requests.push({
			method: request.method(),
			pathname: new URL(request.url()).pathname,
			resourceType: request.resourceType(),
		});
	});

	await page.goto("/#/data-modeling/dimensions/workbench");
	await expect(page.locator("main.dmx-workbench-page h1")).toHaveText("维度建模", { timeout: 20_000 });
	await expect(page.getByRole("button", { name: "列表管理" })).toBeVisible();
	await page.waitForLoadState("networkidle", { timeout: 20_000 });
	const modelListReadsBefore = requests.filter(
		(request) => request.method === "GET" && request.pathname === "/api/modeling/model-specs",
	).length;
	const lifecycleReadsBefore = requests.filter(
		(request) => request.method === "GET" && /\/api\/modeling\/model-specs\/[^/]+\/lifecycle$/.test(request.pathname),
	).length;
	const documentReadsBefore = requests.filter((request) => request.resourceType === "document").length;

	await page.getByRole("button", { name: "列表管理" }).click();
	await expect(page.getByRole("heading", { name: "模型列表" })).toBeVisible();
	await expect(page.getByRole("button", { name: "查看" }).first()).toBeVisible();
	await page.getByLabel("搜索模型列表").fill("日期维度表");
	const targetRow = page
		.locator(".dmx-model-list-table tbody tr")
		.filter({ hasText: "日期维度表" })
		.filter({ has: page.getByRole("button", { name: "编辑" }) });
	await expect(targetRow).toHaveCount(1);
	await targetRow.getByRole("button", { name: "编辑" }).click();

	const editor = page.locator(".dmx-model-editor");
	await expect(editor.getByRole("heading", { name: "基本信息" })).toBeVisible({ timeout: 20_000 });
	await expect(page).toHaveURL(/#\/data-modeling\/dimensions\/workbench\?modelSpecId=/);
	const tableName = editor.getByLabel("表名", { exact: true });
	await expect(tableName).toBeEnabled();
	await expect(editor.getByLabel("实现来源")).toBeVisible();
	if ((await tableName.inputValue()).trim()) {
		await expect(tableName).toHaveValue(/^[a-z][a-z0-9_]*$/);
	} else {
		await expect(editor).toContainText("历史草稿尚未保存物理表名，请补录后保存");
	}
	await expect
		.poll(
			() =>
				requests.filter(
					(request) =>
						request.method === "GET" && /\/api\/modeling\/model-specs\/[^/]+\/lifecycle$/.test(request.pathname),
				).length,
			{ message: "selecting one model must load exactly one model lifecycle" },
		)
		.toBe(lifecycleReadsBefore + 1);
	expect(
		requests.filter((request) => request.method === "GET" && request.pathname === "/api/modeling/model-specs"),
		"model selection must not reload the full model catalog",
	).toHaveLength(modelListReadsBefore);
	expect(
		requests.filter((request) => request.resourceType === "document"),
		"model selection must stay in the current document",
	).toHaveLength(documentReadsBefore);
	await expect(page.getByText("正在加载模型工作台")).toHaveCount(0);

	await page.setViewportSize({ width: 768, height: 900 });
	await expect(tableName).toBeVisible();
	const widths = await page.evaluate(() => ({
		viewport: document.documentElement.clientWidth,
		document: document.documentElement.scrollWidth,
	}));
	expect(widths.document).toBeLessThanOrEqual(widths.viewport + 1);
	expect(failures.modelingWrites, "unexpected API writes").toEqual([]);
	expect(failures.pageErrors, "page errors").toEqual([]);
	expect(failures.requestFailures, "request failures").toEqual([]);
	expect(failures.httpFailures, "HTTP API failures").toEqual([]);
	expect(consoleErrors, "console errors").toEqual([]);
});

test("shows every model detail panel in natural document flow", async ({ page }, testInfo) => {
	await page.setViewportSize({ width: 1366, height: 768 });
	await installMockAuthenticatedState(page);
	await installControlledMaterializationProxy(page);

	await page.goto(`/#/data-modeling/dimensions/workbench?modelSpecId=${CONTROLLED_DATE_MODEL_ID}`);
	await expect(page.locator("main.dmx-workbench-page h1")).toHaveText("维度建模", { timeout: 20_000 });
	await expect(page.locator(".dmx-model-editor").getByRole("heading", { name: "基本信息" })).toBeVisible();
	const readDetailLayout = () =>
		page.locator("fieldset.dmx-editor-fieldset").evaluate((fieldset) => {
			const panels = Array.from(fieldset.querySelectorAll<HTMLElement>(":scope > .dmx-editor-panel"));
			return {
				panelCount: panels.length,
				clippedPanels: panels
					.filter((panel) => panel.scrollHeight > panel.clientHeight + 1)
					.map((panel) => panel.querySelector("h3")?.textContent?.trim() || "未命名详情区"),
				overflowY: getComputedStyle(fieldset).overflowY,
			};
		});
	const desktopLayout = await readDetailLayout();
	expect(desktopLayout.panelCount).toBeGreaterThanOrEqual(3);
	expect(desktopLayout.overflowY).toBe("visible");
	expect(desktopLayout.clippedPanels).toEqual([]);
	await page.screenshot({ path: testInfo.outputPath("model-details-desktop.png"), fullPage: true });

	await page.setViewportSize({ width: 768, height: 900 });
	await page.locator("fieldset.dmx-editor-fieldset > .dmx-editor-panel").last().scrollIntoViewIfNeeded();
	const narrowLayout = await readDetailLayout();
	expect(narrowLayout.panelCount).toBeGreaterThanOrEqual(3);
	expect(narrowLayout.overflowY).toBe("visible");
	expect(narrowLayout.clippedPanels).toEqual([]);
	const narrowWidths = await page.evaluate(() => ({
		document: document.documentElement.scrollWidth,
		viewport: document.documentElement.clientWidth,
	}));
	expect(narrowWidths.document).toBeLessThanOrEqual(narrowWidths.viewport + 1);
	await page.screenshot({ path: testInfo.outputPath("model-details-narrow.png"), fullPage: true });
});

test("builds and submits a release candidate, then opens advanced dbt inside data modeling", async ({
	page,
}, testInfo) => {
	await page.setViewportSize({ width: 1366, height: 768 });
	await installMockAuthenticatedState(page);
	const controlled = await installControlledMaterializationProxy(page);
	const consoleErrors: string[] = [];
	const requestFailures: string[] = [];
	page.on("console", (message) => {
		if (message.type() === "error") consoleErrors.push(message.text());
	});
	page.on("requestfailed", (request) =>
		requestFailures.push(
			`${request.method()} ${new URL(request.url()).pathname} ${request.failure()?.errorText || ""}`,
		),
	);
	const expectedBackgroundReads = new Set([
		"GET /api/modeling/warehouse-plans",
		"GET /api/modeling/data-marts",
		"GET /api/modeling/subject-domains",
		`GET /api/modeling/plans/${CONTROLLED_PLAN_ID}/release-candidates/materializations`,
	]);

	await page.goto(`/#/data-modeling/dimensions/workbench?modelSpecId=${CONTROLLED_DATE_MODEL_ID}`);
	await expect(page.locator("main.dmx-workbench-page h1")).toHaveText("维度建模", { timeout: 20_000 });
	await expect(page.locator(".dmx-model-editor").getByRole("heading", { name: "基本信息" })).toBeVisible();

	await page.getByRole("button", { name: "发布", exact: true }).click();
	const dialog = page.getByRole("dialog").filter({ hasText: "发布与物化" });
	await expect(dialog).toBeVisible();
	await expect(dialog).toContainText("服务端先生成或校验当前实现制品");
	const build = dialog.getByRole("button", { name: "创建并运行" });
	await expect(build).toBeEnabled();
	await build.click();

	await expect.poll(() => controlled.writeSequence).toEqual(["compile", "create-candidate", "lock-candidate"]);
	expect(controlled.compileHeaders).toHaveLength(1);
	expect(controlled.compileHeaders[0].model).toMatch(/^"model-spec:/);
	expect(controlled.compileHeaders[0].implementation).toMatch(/^"model-implementation:/);
	expect(controlled.unexpectedReads.filter((read) => !expectedBackgroundReads.has(read))).toEqual([]);
	expect(controlled.unexpectedWrites).toEqual([]);
	await expect(dialog).not.toContainText("MATERIALIZATION_ARTIFACT_MISSING");
	await dialog.getByRole("button", { name: "发布模型" }).click();
	const submitOnline = dialog.getByRole("button", { name: "提交上线" });
	await expect(submitOnline).toBeEnabled();
	await submitOnline.click();
	await expect
		.poll(() => controlled.writeSequence)
		.toEqual(["compile", "create-candidate", "lock-candidate", "run-quality"]);
	await expect(dialog).toContainText("QUALITY_RUNNING");
	await page.screenshot({ path: testInfo.outputPath("materialization-build-desktop.png"), fullPage: true });

	await page.setViewportSize({ width: 768, height: 900 });
	const narrowDialog = page.getByRole("dialog").filter({ hasText: "发布与物化" });
	if (!(await narrowDialog.isVisible())) await page.getByRole("button", { name: "发布", exact: true }).click();
	await expect(narrowDialog).toBeVisible();
	await expect(narrowDialog).toContainText("QUALITY_RUNNING");
	const box = await narrowDialog.boundingBox();
	expect(box).not.toBeNull();
	expect(box?.x || 0).toBeGreaterThanOrEqual(0);
	expect((box?.x || 0) + (box?.width || 0)).toBeLessThanOrEqual(769);
	await page.screenshot({ path: testInfo.outputPath("materialization-build-narrow.png"), fullPage: true });
	await narrowDialog.getByRole("button", { name: "关闭" }).last().click();
	await page.getByRole("button", { name: "高级 dbt 工作区" }).click();
	const advancedWorkspace = page.locator('section[aria-label="高级 dbt 工作区"]');
	await expect(advancedWorkspace).toBeVisible();
	await expect(advancedWorkspace.getByRole("button", { name: "返回模型设计" })).toBeVisible();
	await expect(advancedWorkspace.getByRole("button", { name: "创建高级草稿" })).toBeEnabled();
	await expect(page.getByRole("dialog")).toHaveCount(0);
	const pageWidths = await page.evaluate(() => ({
		viewport: document.documentElement.clientWidth,
		document: document.documentElement.scrollWidth,
	}));
	expect(pageWidths.document).toBeLessThanOrEqual(pageWidths.viewport + 1);
	await page.screenshot({ path: testInfo.outputPath("advanced-dbt-workspace-narrow.png"), fullPage: true });
	expect(requestFailures).toEqual([]);
	expect(consoleErrors).toEqual([]);
});

/** Global-catalog fixture regression only; these responses do not prove deployed data or authorization. */
async function installGlobalCatalogFixture(page: Page, canSelectDepartment = false) {
	await installMockAuthenticatedState(page);
	await installControlledMaterializationProxy(page);
	const otherPlan = "20000000-0000-0000-0000-000000000002";
	const otherDomain = "30000000-0000-0000-0000-000000000002";
	const models = [
		{ ...controlledDateModel, name: "专利部门模型", domainId: CONTROLLED_DOMAIN_ID },
		{
			...controlledDateModel,
			id: "10000000-0000-0000-0000-000000000002",
			planId: otherPlan,
			domainId: otherDomain,
			name: "财务部门模型",
		},
	];
	const domains = [
		{ id: CONTROLLED_DOMAIN_ID, code: "PATENT", name: "专利数据域", lifecycleStatus: "ACTIVE", children: [] },
		{ id: otherDomain, code: "FINANCE", name: "财务数据域", lifecycleStatus: "ACTIVE", children: [] },
	];
	const network: Array<{ method: string; path: string; query: string; status?: number }> = [];
	const errors: string[] = [];
	page.on("console", (message) => { if (message.type() === "error") errors.push(message.text()); });
	page.on("pageerror", (error) => errors.push(error.message));
	page.on("requestfailed", (request) =>
		errors.push(`${request.method()} ${new URL(request.url()).pathname}: ${request.failure()?.errorText}`),
	);
	page.on("response", (response) => {
		const url = new URL(response.url());
		if (url.pathname.startsWith("/api/"))
			network.push({ method: response.request().method(), path: url.pathname, query: url.search, status: response.status() });
	});
	await page.route((url) => url.pathname.startsWith("/api/"), async (route) => {
		const url = new URL(route.request().url());
		const path = url.pathname;
		const send = (data: unknown) => route.fulfill({
			status: 200, contentType: "application/json", body: JSON.stringify({ status: 200, data, message: "OK" }),
		});
		if (path === "/api/modeling/authorization")
			return send({
				canModel: true, canReleaseModels: true, canSelectDepartment, departmentCode: "PATENT",
				departments: [{ code: "PATENT", name: "专利部门" }, { code: "FINANCE", name: "财务部门" }],
			});
		if (path === `/api/modeling/plans/${CONTROLLED_PLAN_ID}/release-candidates/progress` && route.request().method() === "POST")
			return send({
				environment: "dev", summary: "尚未构建", primary: { action: "NONE", label: "尚未构建" },
				models: [], candidates: [],
			});
		if (path === `/api/modeling/model-specs/${models[0].id}/authoring-context`)
			return send({
				model: models[0], allowedActions: ["EDIT_MODEL"], publishedForkRequired: false,
				provenance: { origin: "SYSTEM_GENERATED", lossless: true },
				projection: { coverage: "FULL", lossless: true, managedPaths: [], rawNodes: [], reasons: [] },
			});
		if (path === "/api/modeling/model-specs/implementation/capabilities")
			return send({
				adapter: "postgres",
				inputModesByModelType: { DIMENSION: ["PHYSICAL_ASSET", "UPSTREAM_MODEL", "GENERATED"] },
				loadStrategies: ["FULL", "INCREMENTAL"],
				materializationsByLoadStrategy: { FULL: ["table", "view"], INCREMENTAL: ["incremental"] },
				settingKeys: [], partitionFieldsSupported: false, incrementalKeyRequired: true,
			});
		if (path === "/api/modeling/model-specs/creation-context")
			return send({ planId: CONTROLLED_PLAN_ID, departmentCode: "PATENT", writable: true });
		if (path === "/api/modeling/model-specs/access-capabilities")
			return send(Object.fromEntries(models.map((model) => [
				model.id,
				{
					canEdit: true, canManage: true, ownerId: "fixture-owner", ownerName: "模拟维护者",
					departmentCode: model.planId === otherPlan ? "FINANCE" : "PATENT",
				},
			])));
		if (path === "/api/catalog/domains/tree") return send(domains);
		if (path === "/api/catalog/domains") return send({ content: domains, totalElements: domains.length });
		if (path === "/api/modeling/dimension-definitions") return send([]);
		if (path === "/api/modeling/model-specs/workbench-summaries") return send([]);
		if (/\/warehouse-plans\/[^/]+\/baseline\/sources$/.test(path)) return send({ bindings: [], totalPages: 0 });
		if (path === "/api/modeling/model-specs" || path === "/api/modeling/model-specs/workbench") {
			const selected = models.filter((model) =>
				(!url.searchParams.get("planId") || model.planId === url.searchParams.get("planId")) &&
				(!url.searchParams.get("domainId") || model.domainId === url.searchParams.get("domainId")));
			if (path.endsWith("/workbench")) return send({
				content: selected.map((model) => ({
					kind: "MODEL_SPEC", id: model.id, name: model.name, code: `fixture_${model.id.slice(-1)}`,
					planId: model.planId, domainId: model.domainId, objectType: model.modelType,
					layer: model.layer, status: model.status, revision: model.revision,
				})),
				totalElements: selected.length, page: Number(url.searchParams.get("page") || 0),
				size: Number(url.searchParams.get("size") || 10), totalPages: selected.length ? 1 : 0,
			});
			return send(selected);
		}
		return route.fallback();
	});
	return { models, otherDomain, network, errors };
}

test("dismisses a restored model tab when the model is no longer available", async ({ page }) => {
	const fixture = await installGlobalCatalogFixture(page);
	const modelId = "10000000-0000-0000-0000-000000000099";
	const tabId = "missing-model";
	const storageKey = "dts.modeling.tabs.v1::PATENT";
	await page.addInitScript(({ storageKey, tabId, modelId }) => {
		localStorage.setItem(storageKey, JSON.stringify([{ id: tabId, query: `modelSpecId=${modelId}` }]));
	}, { storageKey, tabId, modelId });
	await page.route(`**/api/modeling/model-specs/${modelId}`, (route) =>
		route.fulfill({
			status: 404,
			json: { status: -1, message: "ModelSpec was not found", code: "MODEL_SPEC_NOT_FOUND", data: { modelSpecId: modelId } },
		}),
	);

	await page.goto("/#/data-modeling/dimensions/workbench");
	const tabs = page.getByRole("tablist", { name: "打开的模型" });
	const missingTab = tabs.locator(`button[aria-controls="model-tab-${tabId}"]`);
	const list = page.getByRole("region", { name: "模型列表管理" });
	const modelName = fixture.models[0].name;
	await list.getByRole("row").filter({ hasText: modelName }).getByRole("button", { name: /^编\s*辑$/ }).click();
	const modelTab = tabs.getByRole("tab", { name: modelName, exact: true });
	await expect(modelTab).toHaveAttribute("aria-selected", "true");
	await missingTab.click();
	await expect(page.getByText("模型不可打开", { exact: true })).toBeVisible();
	await page.getByRole("button", { name: "返回模型列表", exact: true }).click();

	await expect(list.getByText(modelName, { exact: true })).toBeVisible();
	await expect(page).toHaveURL(/#\/data-modeling\/dimensions\/workbench$/);
	await expect(missingTab).toHaveCount(0);
	await expect.poll(() => page.evaluate((key) => localStorage.getItem(key), storageKey)).not.toContain(modelId);
	await modelTab.click();
	await expect(page.getByRole("button", { name: "业务定义", exact: true })).toBeVisible();
});

for (const viewport of [{ width: 1366, height: 768 }, { width: 390, height: 844 }]) {
	test(`chooses department only for a new model at ${viewport.width}x${viewport.height}`, async ({ page }, testInfo) => {
		await page.setViewportSize(viewport);
		const fixture = await installGlobalCatalogFixture(page, true);
		await page.goto("/#/data-modeling/dimensions/workbench");
		const list = page.getByRole("region", { name: "模型列表管理" });
		await expect(list.getByText(fixture.models[0].name, { exact: true })).toBeVisible();
		await expect(list.getByText(fixture.models[1].name, { exact: true })).toBeVisible();
		await expect(page.getByRole("combobox", { name: "模型所属部门", exact: true })).toHaveCount(0);
		const createButton = list.getByRole("button", { name: "新建模型", exact: true });
		await expect(createButton).toBeEnabled();
		await page.screenshot({ path: testInfo.outputPath("workbench.png") });
		await list.getByRole("row").filter({ hasText: fixture.models[0].name }).getByRole("button", { name: /^编\s*辑$/ }).click();
		await expect(page.getByRole("button", { name: "业务定义", exact: true })).toBeVisible();
		await expect(page.getByRole("combobox", { name: "模型所属部门" })).toHaveCount(0);
		await page.getByRole("tab", { name: "模型列表", exact: true }).click();
		await createButton.click();
		await list.getByRole("button", { name: "创建维度表", exact: true }).click();
		const department = page.getByRole("combobox", { name: "模型所属部门", exact: true });
		await expect(department).toBeVisible();
		const contextPath = "/api/modeling/model-specs/creation-context";
		expect(fixture.network.filter(request => request.path === contextPath)).toEqual([]);
		await department.click();
		await page.locator(".ant-select-dropdown:visible").getByText("专利部门", { exact: true }).click();
		await expect.poll(() => fixture.network.filter(request => request.path === contextPath)
			.map(request => new URLSearchParams(request.query).get("departmentCode"))).toContain("PATENT");
		await page.getByRole("button", { name: "业务定义", exact: true }).click();
		await expect(page.getByRole("textbox", { name: "表中文名", exact: true })).toBeEditable();
		expect(fixture.network.filter(request => request.status && request.status >= 400)).toEqual([]);
		expect(fixture.errors).toEqual([]);
	});
}

for (const viewport of [{ width: 1366, height: 768 }, { width: 390, height: 844 }]) {
	test(`mock global catalog at ${viewport.width}x${viewport.height}`, async ({ page }, testInfo) => {
		await page.setViewportSize(viewport);
		const fixture = await installGlobalCatalogFixture(page);
		try {
			await page.goto("/#/data-modeling/dimensions/workbench");
			const list = page.getByRole("region", { name: "模型列表管理" });
			await expect(list.getByText(fixture.models[0].name, { exact: true })).toBeVisible();
			await expect(list.getByText(fixture.models[1].name, { exact: true })).toBeVisible();
			await expect(list.getByRole("button", { name: "新建模型", exact: true })).toBeEnabled();
			const globalReads = fixture.network.filter((request) =>
				request.path === "/api/modeling/model-specs" || request.path === "/api/modeling/model-specs/workbench");
			expect(globalReads.some((request) => request.path.endsWith("/workbench"))).toBeTruthy();
			expect(globalReads.some((request) => request.path.endsWith("/model-specs"))).toBeTruthy();
			expect(globalReads.every((request) => !new URLSearchParams(request.query).has("planId"))).toBeTruthy();
			await list.getByRole("checkbox", { name: "选择当前页", exact: true }).check();
			await expect(list.getByRole("checkbox", { name: `选择 ${fixture.models[0].name}`, exact: true })).toBeChecked();
			await expect(list.getByRole("checkbox", { name: `选择 ${fixture.models[1].name}`, exact: true })).not.toBeChecked();
			await expect(list.getByRole("button", { name: "生成构建发布单（1）", exact: true })).toBeEnabled();
			await list.getByRole("button", { name: "清空已选", exact: true }).click();
			await list.getByRole("combobox", { name: "按数据域筛选", exact: true }).selectOption(fixture.otherDomain);
			await expect(list.getByText(fixture.models[0].name, { exact: true })).toHaveCount(0);
			await expect(list.getByText(fixture.models[1].name, { exact: true })).toBeVisible();
			expect(fixture.network.some((request) => request.path.endsWith("/workbench") &&
				new URLSearchParams(request.query).get("domainId") === fixture.otherDomain)).toBeTruthy();
			await list.getByRole("checkbox", { name: "选择当前页", exact: true }).check();
			await expect(list.getByRole("checkbox", { name: `选择 ${fixture.models[1].name}`, exact: true })).toBeChecked();
			await list.getByRole("button", { name: "清空已选", exact: true }).click();
			await list.getByRole("combobox", { name: "按数据域筛选", exact: true }).selectOption("");
			await expect(list.getByText(fixture.models[0].name, { exact: true })).toBeVisible();
			await expect(list.getByText(fixture.models[1].name, { exact: true })).toBeVisible();
			expect(fixture.errors).toEqual([]);
			expect(fixture.network.filter((request) => (request.status || 0) >= 400)).toEqual([]);
		} finally {
			await page.screenshot({
				path: testInfo.outputPath(`global-catalog-mock-${viewport.width}x${viewport.height}.png`),
				fullPage: true,
			});
			await testInfo.attach("global-catalog-mock-observations", {
				body: JSON.stringify({ fixtureOnly: true, viewport, network: fixture.network, errors: fixture.errors }, null, 2),
				contentType: "application/json",
			});
		}
	});
}

for (const viewport of [
	{ width: 1366, height: 768 },
	{ width: 390, height: 844 },
]) {
	test(`mock release policy at ${viewport.width}x${viewport.height}`, async ({ page }, testInfo) => {
		await page.setViewportSize(viewport);
		const fixture = await installGlobalCatalogFixture(page);
		fixture.models[1].planId = CONTROLLED_PLAN_ID;
		const candidateId = "50000000-0000-0000-0000-000000000099";
		const runId = "60000000-0000-0000-0000-000000000099";
		let reviewRequired = false;
		let completed = false;
		const writes: Array<{ path: string; body: Record<string, unknown> }> = [];
		const progress = () => ({
			environment: "dev",
			summary: completed ? "发布操作已完成。" : reviewRequired ? "等待审核人确认。" : "试算通过，可以发布。",
			primary: {
				action: completed ? "NONE" : reviewRequired ? "APPROVE" : "PUBLISH",
				label: completed ? "已完成" : reviewRequired ? "通过并发布" : "发布",
				hint: null,
				candidateId,
				candidateVersion: 4,
			},
			models: fixture.models.map((model) => ({
				modelSpecId: model.id,
				modelName: model.name,
				revision: model.revision,
				structure: "READY",
				data: completed ? "PUBLISHED" : reviewRequired ? "REVIEWING" : "TRIAL_PASSED",
				waitingFor: [],
				candidateId,
				note: null,
			})),
			candidates: [
				{
					id: candidateId,
					version: 4,
					origin: "BATCH_WORKBENCH",
					status: completed ? "PUBLISHED" : "REVIEW_PENDING",
					reviewRequired,
					modelSpecIds: fixture.models.map((model) => model.id),
					allowedActions: completed ? [] : reviewRequired ? ["APPROVE", "REJECT"] : ["PUBLISH"],
					primaryBlocker: null,
				},
			],
		});
		await page.route(
			(url) => url.pathname.startsWith("/api/modeling/"),
			async (route) => {
				const path = new URL(route.request().url()).pathname;
				const send = (data: unknown) =>
					route.fulfill({
						status: 200,
						contentType: "application/json",
						body: JSON.stringify({ status: 200, data, message: "OK" }),
					});
				if (path === `/api/modeling/warehouse-plans/${CONTROLLED_PLAN_ID}`)
					return send({
						id: CONTROLLED_PLAN_ID,
						code: "PATENT",
						ownerDepartmentId: "PATENT",
						lifecycleStatus: "ACTIVE",
					});
				if (path.endsWith("/release-candidates/progress")) return send(progress());
				if (path.endsWith("/release-candidates/checks"))
					return send({ canBuild: true, counts: {}, general: [], models: [], plan: {} });
				if (
					path.endsWith(`/release-candidates/${candidateId}/publish`) ||
					path.endsWith(`/release-candidates/${candidateId}/reviews/approve`)
				) {
					writes.push({ path, body: route.request().postDataJSON() });
					completed = true;
					return send({});
				}
				if (path === "/api/modeling/model-spec-imports/delivery-history")
					return send([{ runId, status: "PREVIEWED", createdAt: "2026-11-05T00:00:00Z", modelCount: 2 }]);
				if (path === `/api/modeling/model-spec-imports/${runId}/delivery`)
					return send({
						runId,
						planId: CONTROLLED_PLAN_ID,
						observedAt: "2026-11-05T00:00:00Z",
						rows: fixture.models.map((model) => ({
							uniqueId: model.id,
							modelSpecId: model.id,
							name: model.name,
							layer: model.layer,
							importStatus: "CREATED",
							currentRevision: 2,
							buildStatus: "BUILT",
							excluded: false,
						})),
						candidates: [
							{
								id: candidateId,
								version: 4,
								status: "QUALITY_PASSED",
								environment: "dev",
								modelCount: 2,
								reviewRequired: false,
								excludedModelIds: [],
								allowedActions: ["PUBLISH"],
								qualityState: "PASSED",
								review: fixture.models.map((model) => ({
									modelSpecId: model.id,
									name: model.name,
									layer: model.layer,
									submittedRevision: 2,
									currentRevision: 2,
									changed: false,
								})),
							},
						],
					});
				return route.fallback();
			},
		);
		const screenshot = async (name: string) =>
			page.screenshot({
				path: testInfo.outputPath(`release-policy-mock-${name}-${viewport.width}x${viewport.height}.png`),
				fullPage: true,
			});
		const assertWidth = async () => {
			const widths = await page.evaluate(() => ({
				document: document.documentElement.scrollWidth,
				viewport: document.documentElement.clientWidth,
			}));
			expect(widths.document).toBeLessThanOrEqual(widths.viewport + 1);
			const box = await page.getByRole("dialog").boundingBox();
			expect(box).not.toBeNull();
			expect(box!.x).toBeGreaterThanOrEqual(0);
			expect(box!.x + box!.width).toBeLessThanOrEqual(viewport.width + 1);
		};
		try {
			await page.goto("/#/data-modeling/dimensions/workbench");
			const list = page.getByRole("region", { name: "模型列表管理" });
			await expect(list.getByText(fixture.models[1].name, { exact: true })).toBeVisible();
			await list.getByRole("checkbox", { name: "选择当前页", exact: true }).check();
			const open = list.getByRole("button", { name: "生成构建发布单（2）", exact: true });
			await expect(open).toBeEnabled();
			await open.click();
			let dialog = page.getByRole("dialog");
			await expect(dialog.getByRole("button", { name: /^发\s*布$/ })).toBeEnabled();
			await expect(dialog).not.toContainText(/待审核|尚未审核|审核范围|提交审核|通过并发布/);
			await expect(dialog.getByRole("checkbox", { name: /^本次不发布/ })).toHaveCount(0);
			await assertWidth();
			await screenshot("none-pending");
			await dialog.getByRole("button", { name: /^发\s*布$/ }).click();
			await expect.poll(() => writes.length).toBe(1);
			expect(writes[0].path).toMatch(/\/publish$/);
			await dialog.getByRole("button", { name: "关闭", exact: true }).click();
			reviewRequired = true;
			completed = false;
			await open.click();
			dialog = page.getByRole("dialog");
			await expect(dialog.getByRole("button", { name: "通过并发布", exact: true })).toBeEnabled();
			await dialog.getByRole("checkbox", { name: `本次不发布 ${fixture.models[1].name}`, exact: true }).check();
			await assertWidth();
			await screenshot("all-review");
			await dialog.getByRole("button", { name: "通过并发布", exact: true }).click();
			await expect.poll(() => writes.length).toBe(2);
			expect(writes[1].path).toMatch(/\/reviews\/approve$/);
			expect(writes[1].body.excludedModelIds).toEqual([fixture.models[1].id]);
			await dialog.getByRole("button", { name: "关闭", exact: true }).click();
			await page.goto("/#/data-modeling/dimensions/reverse");
			await page.getByRole("button", { name: "查看批次进度", exact: true }).click();
			dialog = page.getByRole("dialog");
			await expect(dialog.getByRole("button", { name: "模型范围与质量概况", exact: true })).toBeVisible();
			await expect(dialog).not.toContainText(/待审核|尚未审核|审核范围|提交审核|通过并发布/);
			await assertWidth();
			await screenshot("batch-none");
			expect(fixture.errors).toEqual([]);
			expect(fixture.network.filter((request) => (request.status || 0) >= 400)).toEqual([]);
		} finally {
			await testInfo.attach("release-policy-mock-observations", {
				body: JSON.stringify(
					{ fixtureOnly: true, viewport, writes, network: fixture.network, errors: fixture.errors },
					null,
					2,
				),
				contentType: "application/json",
			});
		}
	});
}
