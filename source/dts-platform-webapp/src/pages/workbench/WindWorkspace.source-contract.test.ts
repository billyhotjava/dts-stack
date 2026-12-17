import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");
const config = "../../../../dts-admin/src/main/resources/config/data/";
const seed = JSON.parse(read(`${config}portal-menu-seed.json`)).portalNavSections;
const defaults = JSON.parse(read(`${config}role-menu-defaults.json`));
const zh = JSON.parse(read("../../locales/lang/zh_CN/sys.json")).sys.nav.portal;

test("风电入口沿用门户授权，三类快捷操作均指向已有菜单", () => {
	const source = read("./WindWorkspace.tsx");
	assert.match(source, /links\.filter\(\(\[, route\]\) => canAccess\(route\)\)/);
	assert.match(source, /available\.map/);
	for (const title of ["全工况设计", "全尺寸试验", "现场运行"]) assert.ok(source.includes(title));
	const paths = Array.from(source.matchAll(/"(\/[^"]+)"/g), (match) => match[1]);
	assert.equal(paths.length, 9);
	for (const route of paths) {
		assert.ok(
			defaults.some((entry: { route: string }) => entry.route === route),
			route,
		);
	}
});

test("菜单种子、业务端翻译及工作台默认授权的显示名称一致", () => {
	const entries = seed.flatMap((item: { children?: unknown[] }) => [item, ...(item.children ?? [])]);
	for (const key of ["workbench", "workbenchOverview", "dataStandards", "dataMetrics", "governanceOperations"]) {
		const entry = entries.find((item: { titleKey: string }) => item.titleKey === `sys.nav.portal.${key}`);
		assert.equal(entry.title, zh[key]);
	}
	assert.equal(defaults.find((entry: { route: string }) => entry.route === "/workbench").title, zh.workbenchOverview);
});

test("风电导航沿用全部既有一级分组，中心只作为工作台视图展示", () => {
	const { windLayout } = JSON.parse(read(`${config}portal-menu-seed.json`));
	const groups = windLayout.flatMap((item: { sections?: string[] }) => item.sections ?? []);
	assert.deepEqual(groups.sort(), seed.map((item: { key: string }) => item.key).sort());
	assert.deepEqual(
		windLayout.map((item: { key: string }) => item.key),
		["workbench", "design", "test", "operation", "models", "consumption", "data", "studio"],
	);
	assert.match(read("./index.tsx"), /WindCenterPage/);
	assert.doesNotMatch(read("./WindPreview.tsx"), /fetch\(|api\.(post|put|delete)|@\/api\//);
});
