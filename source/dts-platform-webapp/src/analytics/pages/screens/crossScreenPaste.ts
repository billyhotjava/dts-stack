import { bindDatabasePlaceholders, DATABASE_PLACEHOLDER, resolveSingleDatabase } from "./screenConfigMerge";
import { normalizeComponent, normalizeGlobalVariables } from "./screenSpec";
import type { ScreenComponent, ScreenConfig, ScreenGlobalVariable } from "./types";
import { findVariableReferences } from "./variableReferences";

/** Components brought from elsewhere: another screen's clipboard or a JSON snippet (sprint108 F2-T03). */
export interface ComponentSnippet {
	components: unknown[];
	variables: ScreenGlobalVariable[];
	sourceScreenName?: string;
}

export const SNIPPET_FORMATS = "可以粘贴：复制组件得到的内容、单个组件对象、组件数组";

export function parseComponentSnippet(text: string): ComponentSnippet | { error: string } {
	let parsed: unknown;
	try {
		parsed = JSON.parse(text);
	} catch (error) {
		return { error: `JSON 格式错误：${error instanceof Error ? error.message : String(error)}` };
	}
	if (Array.isArray(parsed)) return { components: parsed, variables: [] };
	if (parsed && typeof parsed === "object") {
		const row = parsed as Record<string, unknown>;
		if (row.version === 1 && Array.isArray(row.components)) {
			return {
				components: row.components,
				variables: normalizeGlobalVariables(row.variables),
				sourceScreenName: typeof row.sourceScreenName === "string" ? row.sourceScreenName : undefined,
			};
		}
		if (typeof row.type === "string") return { components: [row], variables: [] };
	}
	return { error: `不认识的格式。${SNIPPET_FORMATS}` };
}

export interface PreparedPaste {
	components: ScreenComponent[];
	invalid: string[];
	/** Variables the components use that this screen lacks; the snippet's definition when it has one. */
	missingVariables: ScreenGlobalVariable[];
	/** Components with {{DATABASE_ID}} when the screen does not use exactly one database (merge rules §6). */
	pendingDatabase: string[];
	autoDatabase?: number | string;
}

function asScreen(target: ScreenConfig, components: ScreenComponent[]): ScreenConfig {
	return { ...target, components, pages: [] };
}

export function preparePaste(snippet: ComponentSnippet, target: ScreenConfig): PreparedPaste {
	const invalid: string[] = [];
	const components: ScreenComponent[] = [];
	snippet.components.forEach((item, index) => {
		const warnings: string[] = [];
		const component = normalizeComponent(item, index, warnings);
		if (component) components.push(component);
		else invalid.push(`第 ${index + 1} 个组件无效：${warnings.join("；") || "缺少组件类型"}`);
	});

	const existing = new Set((target.globalVariables ?? []).map((variable) => variable.key));
	const definitions = new Map(snippet.variables.map((variable) => [variable.key, variable]));
	const missingVariables = [...findVariableReferences(components)]
		.filter((key) => !existing.has(key))
		.map((key) => definitions.get(key) ?? { key, label: key, type: "string" as const, defaultValue: "" });

	const withPlaceholder = components
		.filter((component) => JSON.stringify(component).includes(DATABASE_PLACEHOLDER))
		.map((component) => component.id);
	const single = withPlaceholder.length > 0 ? resolveSingleDatabase(target) : undefined;
	return {
		components,
		invalid,
		missingVariables,
		pendingDatabase: single === undefined ? withPlaceholder : [],
		...(single !== undefined ? { autoDatabase: single } : {}),
	};
}

/** The components ready for PASTE_COMPONENTS, placeholders bound to the screen's or the chosen database. */
export function finishPaste(prepared: PreparedPaste, target: ScreenConfig, databaseId?: number): ScreenComponent[] {
	const screen = asScreen(target, JSON.parse(JSON.stringify(prepared.components)) as ScreenComponent[]);
	const database = databaseId ?? prepared.autoDatabase;
	if (database !== undefined) bindDatabasePlaceholders(screen, database);
	return screen.components;
}
