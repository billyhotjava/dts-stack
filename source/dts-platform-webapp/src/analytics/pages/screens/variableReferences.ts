/**
 * Global variables a piece of screen JSON uses (sprint108 F2): `{{name}}` in any string, and the keys that bind a
 * variable directly (filters, visibility rules, SQL parameter bindings, interaction mappings).
 */
const TEMPLATE = /\{\{\s*([A-Za-z_][A-Za-z0-9_:.-]*)\s*\}\}/g;
const BINDING_KEYS = new Set([
	"variableKey",
	"startVariableKey",
	"endVariableKey",
	"targetVariableKey",
	"visibilityVariableKey",
]);
const NOT_VARIABLES = new Set(["DATABASE_ID"]);

export function findVariableReferences(value: unknown, out = new Set<string>()): Set<string> {
	if (typeof value === "string") {
		for (const match of value.matchAll(TEMPLATE)) {
			if (!NOT_VARIABLES.has(match[1])) out.add(match[1]);
		}
		return out;
	}
	if (Array.isArray(value)) {
		for (const item of value) findVariableReferences(item, out);
		return out;
	}
	if (value && typeof value === "object") {
		for (const [key, child] of Object.entries(value as Record<string, unknown>)) {
			if (BINDING_KEYS.has(key) && typeof child === "string" && child.trim()) out.add(child.trim());
			findVariableReferences(child, out);
		}
	}
	return out;
}
