import { expect, test } from "@playwright/test";

test("填报表单支持新建 ODS 表和从已有表生成映射", async ({ page }, testInfo) => {
	const errors: string[] = [];
	page.on("pageerror", (error) => errors.push(error.message));
	page.on("console", (event) => {
		if (event.type() === "error") errors.push(event.text());
	});
	page.on("response", (response) => {
		if (response.status() >= 400) errors.push(response.url());
	});
	await page.addInitScript(() => {
		const now = String(Date.now());
		localStorage.setItem(
			"dts.platform.userStore",
			JSON.stringify({
				state: {
					userInfo: {
						username: "fill-admin",
						fullName: "填报管理员",
						roles: ["ROLE_OP_ADMIN"],
						permissions: [],
						enabled: true,
					},
					userToken: { authenticated: true },
				},
				version: 0,
			}),
		);
		localStorage.setItem("dts.platform.session.loginTs", now);
		localStorage.setItem("dts.platform.session.lastActivity", now);
	});
	const saved: Record<string, unknown>[] = [];
	await page.route("**/runtime-config.js", (route) =>
		route.fulfill({ contentType: "application/javascript", body: "window.__RUNTIME_CONFIG__ = {};" }),
	);
	await page.route("**/api/**", (route) => {
		const request = route.request();
		const { pathname, searchParams } = new URL(request.url());
		let data: unknown = { authenticated: true };
		if (pathname.endsWith("/menu/tree"))
			data = [
				{
					id: 1,
					name: "dataFilling",
					displayName: "数据填报",
					path: "/foundation/data-sources/filling",
					deleted: false,
					children: [],
				},
			];
		if (pathname.endsWith("/filling/forms")) {
			if (request.method() === "POST") saved.push(request.postDataJSON());
			data = request.method() === "GET" ? [] : { id: "saved" };
		}
		if (pathname.endsWith("/targets/sources")) data = [{ id: "d01", name: "项目数仓" }];
		if (pathname.endsWith("/targets/schemas")) data = ["ods"];
		if (pathname.endsWith("/targets/tables")) data = searchParams.get("sourceId") === "d01" ? ["ods_project_info"] : [];
		if (pathname.endsWith("/targets/columns"))
			data = [
				{ name: "id", label: "自动编号", sqlType: "int8", type: "NUMBER", writable: false },
				{ name: "project_name", label: "项目名称", sqlType: "varchar", type: "STRING", writable: true, required: true },
				{ name: "budget", label: "项目预算", sqlType: "numeric", type: "NUMBER", writable: true, required: false },
			];
		return route.fulfill({ json: { status: 200, data, message: "OK" } });
	});
	await page.setViewportSize({ width: 1366, height: 768 });
	await page.goto("/#/foundation/data-sources/filling");
	const create = page.getByRole("button", { name: "新建表单" });
	await expect(create).toBeVisible({ timeout: 12000 });
	const fillName = async (code: string) => {
		await create.click();
		await page.getByPlaceholder("例如：MONTHLY_BUDGET").fill(code);
		await page.getByPlaceholder("例如：月度预算填报表").fill("项目信息");
	};
	await fillName("NEW_PROJECT");
	await page.getByPlaceholder("例如：ods_project_info").fill("ods_new");
	await page.getByRole("dialog").getByText("填报字段设计", { exact: false }).click();
	await page.screenshot({ path: testInfo.outputPath("ods-new.png"), animations: "disabled" });
	await page.getByRole("button", { name: "保存表单" }).click();
	await expect.poll(() => saved.length).toBe(1);
	expect(saved[0]).toMatchObject({
		targetMode: "CREATE",
		targetSourceId: null,
		targetSchema: "ods",
		targetTable: "ods_new",
	});
	await expect(page.getByRole("dialog")).toHaveCount(0);
	await fillName("PROJECT_INFO");
	await page.getByText("写入已有 ODS 表", { exact: true }).click();
	await page.getByText("平台数据库", { exact: true }).click();
	await page.locator(".ant-select-item-option-content").filter({ hasText: "项目数仓" }).first().click();
	await page.getByRole("dialog").getByRole("combobox").nth(2).click();
	await page.locator(".ant-select-item-option-content").filter({ hasText: "ods_project_info" }).first().click();
	await expect(page.locator('input[value="project_name"]')).toBeVisible();
	await expect(page.locator('input[value="自动编号"]')).toHaveCount(0);
	await page.locator('input[value="project_name"]').fill("title");
	await page.getByRole("dialog").getByText("填报字段设计", { exact: false }).click();
	await expect(page.getByText("填报表单已创建")).toHaveCount(0);
	await expect(page.getByRole("button", { name: "保存表单" })).toBeEnabled();
	for (const width of [1366, 390]) {
		await page.setViewportSize({ width, height: width === 1366 ? 768 : 844 });
		const dialog = page.getByRole("dialog");
		await expect(dialog).toBeVisible();
		await expect.poll(() => dialog.evaluate((el) => el.scrollWidth <= el.clientWidth + 1)).toBe(true);
		await page.screenshot({ path: testInfo.outputPath("ods-" + width + ".png"), animations: "disabled" });
	}
	await page.getByRole("button", { name: "保存表单" }).click();
	await expect.poll(() => saved.length).toBe(2);
	expect(saved[1]).toMatchObject({
		targetMode: "EXISTING",
		targetSourceId: "d01",
		targetSchema: "ods",
		targetTable: "ods_project_info",
		fields: [
			{ name: "title", targetColumn: "project_name", required: true },
			{ name: "budget", targetColumn: "budget" },
		],
	});
	expect(errors).toEqual([]);
});
