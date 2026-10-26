import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { renderToStaticMarkup } from "react-dom/server";
import { beforeAll, describe, expect, it } from "vitest";
import Icon from "./icon";
import registerLocalIcons from "./register-icons";

const componentDir = path.dirname(fileURLToPath(import.meta.url));
const webappRoot = path.resolve(componentDir, "../../..");
const repoRoot = path.resolve(webappRoot, "../..");

beforeAll(async () => {
	await registerLocalIcons();
});

describe("offline icons", () => {
	it("uses the offline renderer and registers icons in the same offline store", () => {
		for (const file of ["icon.tsx", "register-icons.ts"]) {
			const source = fs.readFileSync(path.join(componentDir, file), "utf8");
			expect(source).toContain('from "@iconify/react/offline"');
			expect(source).not.toMatch(/from ["']@iconify\/react["']/);
		}
	});

	it.each([
		"solar:widget-3-bold-duotone",
		"solar:database-bold-duotone",
		"solar:cube-bold-duotone",
		"solar:function-bold-duotone",
		"eva:arrow-ios-forward-fill",
		"carbon:information-filled",
		"mdi:collapse-all-outline",
		"material-symbols:tab-close-outline",
		"lucide:repeat-2",
		"ion:close-outline",
		"bi:check-all",
	])("renders bundled %s immediately without loading remote data", (icon) => {
		const html = renderToStaticMarkup(<Icon icon={icon} size={24} />);
		expect(html).toContain("<svg");
		expect(html).toMatch(/<(path|g|circle|rect|polygon|line|polyline)/);
		expect(html).toContain('width="24"');
	});

	it.each(["local:ic-menu", "local:ic-logo-sci-fi-data", "Sync", "refresh-cw"])(
		"preserves existing local and Lucide icon %s",
		(icon) => {
			expect(renderToStaticMarkup(<Icon icon={icon} />)).toContain("<svg");
		},
	);

	it.each(["solar:unknown-customer-icon", "custom:unknown-customer-icon", "local:missing", "UnknownIcon"])(
		"renders a local default for unknown %s",
		(icon) => {
			const html = renderToStaticMarkup(<Icon icon={icon} size={28} color="#123456" />);
			expect(html).toContain("<svg");
			expect(html).toBe(renderToStaticMarkup(<Icon icon="local:ic-menu" size={28} color="#123456" />));
			expect(html).toContain('width="28"');
			expect(html).toContain("color:#123456");
		},
	);

	it("retains the legacy name prop and empty icon behavior", () => {
		expect(renderToStaticMarkup(<Icon name="solar:widget-3-bold-duotone" />)).toContain("<svg");
		expect(renderToStaticMarkup(<Icon />)).toBe("");
	});

	it("preserves explicitly configured image icons", () => {
		const html = renderToStaticMarkup(<Icon icon="url:/assets/connector-icons/database.svg" size={32} />);
		expect(html).toContain('src="/assets/connector-icons/database.svg"');
		expect(html).toContain("width:32px");
	});

	it("bundles every third-party icon referenced by source and built-in menus", () => {
		const bundle = JSON.parse(fs.readFileSync(path.join(componentDir, "bundled-icons.json"), "utf8"));
		const prefixes = new Set(Object.keys(bundle).map((name) => name.split(":")[0]));
		const missing = new Set<string>();
		const visit = (dir: string) => {
			for (const item of fs.readdirSync(dir, { withFileTypes: true })) {
				const file = path.join(dir, item.name);
				if (item.isDirectory()) {
					visit(file);
				} else if (/\.(tsx?|json|xml)$/.test(file) && !file.includes(".test.") && !file.startsWith(componentDir)) {
					for (const match of fs
						.readFileSync(file, "utf8")
						.matchAll(/\b([a-z][a-z0-9-]*):([a-z0-9]+(?:-[a-z0-9]+)*)/g)) {
						if (prefixes.has(match[1]) && !Object.hasOwn(bundle, match[0])) missing.add(match[0]);
					}
				}
			}
		};
		visit(path.join(webappRoot, "src"));
		visit(path.join(repoRoot, "source/dts-admin/src/main/resources/config/data"));
		visit(path.join(repoRoot, "source/dts-admin/src/main/resources/config/liquibase/changelog"));
		expect([...missing]).toEqual([]);
		for (const icon of Object.values(bundle) as { body: string; width: number; height: number }[]) {
			expect(icon.body).toMatch(/^\s*</);
			expect(icon.width).toBeGreaterThan(0);
			expect(icon.height).toBeGreaterThan(0);
		}
	});
});
