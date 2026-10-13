import { describe, expect, it } from "vitest";
import { createConfigFromTemplate, getTemplateById, screenTemplates } from "./screenTemplates";
import type { ScreenComponent } from "./types";

const rawSqlComponents = (components: ScreenComponent[]) =>
	components.filter((component) => {
		const type = component.dataSource?.sourceType ?? component.dataSource?.type;
		return type === "sql" || type === "database";
	});

describe("createConfigFromTemplate", () => {
	it("does not carry the template's raw SQL bindings into a new screen", () => {
		const template = getTemplateById("fin-project-fund");
		expect(template).toBeDefined();
		if (!template) return;
		expect(rawSqlComponents(template.config.components).length).toBeGreaterThan(0);

		const config = createConfigFromTemplate(template);

		expect(rawSqlComponents(config.components)).toEqual([]);
		const kpi = config.components.find((component) => component.name === "总经费");
		expect(kpi?.config).toMatchObject({ title: "总经费", unit: "万元" });
	});

	it("leaves no raw SQL binding in any built-in template instance", () => {
		for (const template of screenTemplates) {
			const config = createConfigFromTemplate(template);
			const pageComponents = (config.pages ?? []).flatMap((page) => page.components);
			expect(rawSqlComponents([...config.components, ...pageComponents]), template.id).toEqual([]);
		}
	});
});
