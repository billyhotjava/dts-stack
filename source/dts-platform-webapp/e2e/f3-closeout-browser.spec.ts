import { expect, test } from "@playwright/test";
import { binding, consumption, graph, model, runId } from "./fixtures/f3-closeout/data";

for (const viewport of [
	{ width: 1366, height: 768 },
	{ width: 390, height: 844 },
]) {
	test(`fixed version, ownership and consumption at ${viewport.width}`, async ({ page }, testInfo) => {
		const errors: string[] = [];
		const mutations: Array<{ path: string; body: any }> = [];
		page.on("pageerror", (error) => errors.push(error.message));
		await page.setViewportSize(viewport);
		// Keep the browser on a real insecure origin; serve only fixture assets through loopback.
		// This also avoids older Chromium's host-proxy handling in the local test environment.
		await page.route(
			(url) => url.hostname === "f3-ui.test",
			async (route) => {
				const target = new URL(route.request().url());
				target.hostname = "127.0.0.1";
				const response = await route.fetch({ url: target.toString() });
				return route.fulfill({ response });
			},
		);
		await page.route(
			(url) => url.pathname.startsWith("/api/") || url.pathname.startsWith("/platform/api/"),
			async (route) => {
				const path = new URL(route.request().url()).pathname;
				const request = route.request();
				if (request.method() === "POST") mutations.push({ path, body: request.postDataJSON() });
				if (path.endsWith("/version-graphs/options"))
					return route.fulfill({
						json: {
							status: 200,
							data: {
								bindings: [binding],
								moreBindings: false,
								recentRuns: [{ id: runId, bindingVersion: 3, status: "SUCCEEDED", observedAt: graph.observedAt }],
								observedAt: graph.observedAt,
							},
						},
					});
				if (path.endsWith("/version-graphs")) return route.fulfill({ json: { status: 200, data: graph } });
				if (path.endsWith("/consumers")) {
					if (new URL(request.url()).searchParams.has("afterModelId"))
						return route.fulfill({ status: 503, json: { status: 503, message: "后续范围读取失败" } });
					return route.fulfill({ json: { status: 200, data: consumption } });
				}
				if (path.endsWith("/structure-ownership-confirmations"))
					return route.fulfill({
						json: { status: 200, data: { confirmationId: "confirmed-review", modelSpecId: model.id, replayed: false } },
					});
				return route.fulfill({ status: 403, json: { status: 403, message: "此隔离用例未授权其他能力" } });
			},
		);
		await page.goto("/e2e/fixtures/f3-closeout/index.html");
		await expect(page.getByRole("heading", { name: "F3组件浏览器回归" }), JSON.stringify(errors)).toBeVisible();
		expect(await page.evaluate(() => isSecureContext)).toBe(false);
		await page.getByText("部署与运行版本图谱", { exact: true }).click();
		await page.getByLabel("版本图谱范围").selectOption("RUN");
		await page.getByLabel("版本图谱任务").selectOption(binding.id);
		await page.getByLabel("版本图谱运行记录").selectOption(runId);
		await page.getByRole("button", { name: "查看固定版本图谱", exact: true }).click();
		await expect(page.getByLabel("版本回归")).toContainText("historical-target");
		await expect(page.getByLabel("版本回归")).toContainText("未采集");
		await page.getByRole("button", { name: "查看固定版本图谱", exact: true }).click();
		await expect(page.getByLabel("版本回归")).toContainText("historical-target");
		const ods = page.getByLabel("ODS消费关系");
		await ods
			.getByRole("button", { name: /查询|读取/ })
			.first()
			.click();
		await expect(ods).toContainText("付款明细");
		await ods.getByRole("button", { name: /继续/ }).click();
		await expect(ods.getByRole("alert")).toBeVisible();
		await expect(ods).toContainText("付款明细");
		const ownership = page.getByLabel("归属回归");
		const confirm = ownership.getByRole("button", { name: /确认/ });
		await expect(confirm).toBeDisabled();
		await page.getByLabel("归属确认依据").fill("核对来源及历史记录后确认归属");
		await ownership.getByRole("checkbox").check();
		await confirm.click();
		await expect(ownership).toContainText("confirmed-review");
		expect(mutations).toHaveLength(1);
		expect(mutations[0].body).toMatchObject({ ownershipConfirmed: true, modelSpecId: model.id });
		expect(mutations[0].body.idempotencyKey).toMatch(/^[0-9a-f-]{36}$/);
		expect(mutations[0].path).toContain("/structure-ownership-confirmations");
		expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(true);
		expect(errors).toEqual([]);
		await page.screenshot({ path: testInfo.outputPath(`components-${viewport.width}.png`), fullPage: true });
		testInfo.annotations.push({
			type: "scope",
			description: "Real production components; mocked HTTP; no product login, deployment or business acceptance.",
		});
	});
}
