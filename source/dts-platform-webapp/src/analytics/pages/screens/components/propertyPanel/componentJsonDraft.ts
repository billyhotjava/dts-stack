import { componentLibrary } from "../../componentLibrary";
import { COMPONENT_CONFIG_SCHEMAS } from "../../configSchema/schemas";
import { diffScreenConfigs, type PropertyChange } from "../../screenConfigDiff";
import { stableEqual } from "../../screenConfigMerge";
import { normalizeComponent } from "../../screenSpec";
import type { ScreenComponent, ScreenConfig } from "../../types";

/** "编辑配置 JSON" (sprint108 F2-T01): what the dialog shows, checks and applies. */
export interface ComponentJsonCheck {
	errors: string[];
	warnings: string[];
	next?: ScreenComponent;
	changes: PropertyChange[];
	/** New config keys the editor knows nothing about; a hint only. */
	unknownKeys: string[];
}

/** The component without id and type, which the dialog shows in its title and never lets change. */
export function componentJsonText(component: ScreenComponent): string {
	const { id: _id, type: _type, ...rest } = component;
	return JSON.stringify(rest, null, 2);
}

function parseError(text: string, error: unknown): string {
	const message = error instanceof Error ? error.message : String(error);
	const position = Number(/position (\d+)/.exec(message)?.[1]);
	if (!Number.isFinite(position)) return `JSON 格式错误：${message}`;
	const before = text.slice(0, position).split("\n");
	return `JSON 格式错误：第 ${before.length} 行第 ${before[before.length - 1].length + 1} 列（${message}）`;
}

function knownConfigKeys(type: string): Set<string> {
	const keys = new Set<string>();
	for (const field of COMPONENT_CONFIG_SCHEMAS[type as ScreenComponent["type"]]?.fields ?? []) {
		keys.add(field.key.split(".")[0]);
	}
	for (const category of componentLibrary) {
		for (const item of category.items) {
			if (item.type === type) Object.keys(item.defaultConfig ?? {}).forEach((key) => keys.add(key));
		}
	}
	return keys;
}

function screenOf(component: ScreenComponent): ScreenConfig {
	return { id: "", name: "", width: 1920, height: 1080, backgroundColor: "#000", components: [component] };
}

export function checkComponentJson(component: ScreenComponent, text: string): ComponentJsonCheck {
	const result: ComponentJsonCheck = { errors: [], warnings: [], changes: [], unknownKeys: [] };
	let parsed: unknown;
	try {
		parsed = JSON.parse(text);
	} catch (error) {
		result.errors.push(parseError(text, error));
		return result;
	}
	if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
		result.errors.push("内容必须是一个 JSON 对象");
		return result;
	}
	const row = parsed as Record<string, unknown>;
	for (const key of ["id", "type"]) {
		if (key in row) result.errors.push(`${key} 不能在这里修改`);
	}
	if (result.errors.length > 0) return result;

	const next = normalizeComponent({ ...row, id: component.id, type: component.type }, 0, result.warnings);
	if (!next) {
		result.errors.push("组件无效，不能应用");
		return result;
	}
	result.next = next;
	result.changes = diffScreenConfigs(screenOf(component), screenOf(next)).componentChanges[0]?.propertyChanges ?? [];
	if (!stableEqual(component.actions, next.actions)) {
		result.changes.push({ path: "actions", oldValue: component.actions, newValue: next.actions });
	}
	const known = knownConfigKeys(component.type);
	result.unknownKeys = Object.keys(next.config ?? {}).filter(
		(key) => !key.startsWith("_") && !(key in (component.config ?? {})) && !known.has(key),
	);
	return result;
}

/** What UPDATE_COMPONENT merges in: the whole new object, and undefined for top-level keys that were removed. */
export function componentUpdates(original: ScreenComponent, next: ScreenComponent): Partial<ScreenComponent> {
	const updates: Record<string, unknown> = { ...next };
	for (const key of Object.keys(original)) {
		if (!(key in next)) updates[key] = undefined;
	}
	return updates as Partial<ScreenComponent>;
}
