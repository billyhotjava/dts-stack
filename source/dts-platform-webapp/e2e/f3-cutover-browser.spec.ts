import { test, expect } from "@playwright/test";
import { model } from "./fixtures/f3-closeout/data";
for (const width of [1366, 390])
	test(`structure entry uses only the new command at ${width}`, async ({ page }, info) => {
		const errors: string[] = [],
			writes: string[] = [];
		page.on("pageerror", (error) => errors.push(error.message));
		await page.setViewportSize({ width, height: width === 1366 ? 768 : 844 });
		await page.route(
			(url) => url.hostname === "f3-ui.test",
			async (route) => {
				const target = new URL(route.request().url());
				target.hostname = "127.0.0.1";
				const response = await route.fetch({ url: target.toString() });
				return route.fulfill({ response });
			},
		);
		let built = false;
		const progress = () => ({
			environment: "dev",
			summary: "独立事实",
			primary: {
				action: built ? "NONE" : "BUILD",
				label: built ? "表结构已就绪" : "创建表结构",
				hint: null,
				candidateId: null,
				candidateVersion: null,
			},
			models: [
				{
					modelSpecId: model.id,
					modelName: "项目付款明细",
					revision: 2,
					structure: built ? "READY" : "NONE",
					data: "NONE",
					waitingFor: [],
					candidateId: null,
					note: null,
					progress: {
						state: "NOT_READY",
						reasonCode: "MODEL_BUILD_REQUIRED",
						message: built ? "表结构已创建，尚未执行数据运行" : "尚未创建表结构",
						upstreams: [],
					},
				},
			],
		});
		await page.route(
			(url) => url.pathname.startsWith("/api/") || url.pathname.startsWith("/platform/api/"),
			async (route) => {
				const path = new URL(route.request().url()).pathname;
				let data: unknown;
				if (path.endsWith("/modeling/authorization"))
					data = {
						canModel: true,
						canReleaseModels: true,
						canSelectDepartment: false,
						departmentCode: "D1",
						departments: [],
					};
				else if (path.endsWith("/facts/scopes")) data = [];
				else if (path.endsWith("/release-candidates/checks"))
					data = {
						models: [
							{ modelSpecId: model.id, modelName: model.name, revision: 2, implementationRevision: 1, issues: [] },
						],
						counts: {},
						general: [],
						plan: { odsPreparation: [] },
					};
				else if (path.endsWith("/release-candidates/progress/build")) {
					writes.push(path);
					expect(route.request().postDataJSON()).toEqual({
						environment: "dev",
						modelSpecIds: [model.id],
						expectedVersions: [{ modelSpecId: model.id, revision: 2, implementationRevision: 1 }],
					});
					expect(route.request().headers()["idempotency-key"]).toBeTruthy();
					built = true;
					data = { started: true, structureBuild: null, progress: progress() };
				} else if (path.endsWith("/release-candidates/progress")) data = progress();
				else throw new Error(`Unexpected API ${path}`);
				return route.fulfill({ json: { status: 200, data } });
			},
		);
		await page.goto("/e2e/fixtures/f3-cutover/index.html");
		await page.getByRole("button", { name: "创建表结构", exact: true }).click();
		await page.getByRole("button", { name: "创建表结构", exact: true }).click();
		await expect(page.getByRole("button", { name: "表结构已就绪", exact: true })).toBeDisabled();
		await expect(page.getByRole("status")).toContainText("数据计算需另行确认运行计划");
		expect(writes).toHaveLength(1);
		expect(errors).toEqual([]);
		expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(true);
		await page.screenshot({ path: info.outputPath(`structure-${width}.png`), fullPage: true });
	});
