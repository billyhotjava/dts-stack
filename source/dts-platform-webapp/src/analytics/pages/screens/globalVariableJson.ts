import { diffScreenConfigs } from "./screenConfigDiff";
import { normalizeGlobalVariables, VARIABLE_KEY_PATTERN } from "./screenSpec";
import type { ScreenComponent, ScreenConfig, ScreenGlobalVariable } from "./types";
import { findVariableReferences } from "./variableReferences";

/** 全局变量中心 → JSON (sprint108 F2-T02): the whole variable list edited as JSON. */
export interface VariablesJsonCheck {
	errors: string[];
	warnings: string[];
	next?: ScreenGlobalVariable[];
	changes: string[];
}

export function variablesJsonText(variables: ScreenGlobalVariable[]): string {
	return JSON.stringify(variables, null, 2);
}

function cycleFrom(start: string, parents: Map<string, string>): string[] | null {
	const path = [start];
	let current = parents.get(start);
	while (current) {
		if (current === start) return [...path, start];
		if (path.includes(current)) return null; // a cycle that does not pass through start; reported from its own member
		path.push(current);
		current = parents.get(current);
	}
	return null;
}

function screenOf(variables: ScreenGlobalVariable[]): ScreenConfig {
	return {
		id: "",
		name: "",
		width: 1920,
		height: 1080,
		backgroundColor: "#000",
		components: [],
		globalVariables: variables,
	};
}

export function checkVariablesJson(
	current: ScreenGlobalVariable[],
	text: string,
	components: ScreenComponent[],
): VariablesJsonCheck {
	const result: VariablesJsonCheck = { errors: [], warnings: [], changes: [] };
	let parsed: unknown;
	try {
		parsed = JSON.parse(text);
	} catch (error) {
		result.errors.push(`JSON 格式错误：${error instanceof Error ? error.message : String(error)}`);
		return result;
	}
	if (!Array.isArray(parsed)) {
		result.errors.push("内容必须是变量数组");
		return result;
	}
	const seen = new Set<string>();
	parsed.forEach((row, index) => {
		const key = row && typeof row === "object" ? (row as { key?: unknown }).key : undefined;
		const trimmed = typeof key === "string" ? key.trim() : "";
		if (!trimmed) result.errors.push(`第 ${index + 1} 个变量缺少 key`);
		else if (!VARIABLE_KEY_PATTERN.test(trimmed)) result.errors.push(`变量 key 不合规：${trimmed}`);
		else if (seen.has(trimmed)) result.errors.push(`变量 key 重复：${trimmed}`);
		seen.add(trimmed);
	});
	if (result.errors.length > 0) return result;

	const next = normalizeGlobalVariables(parsed);
	const keys = new Set(next.map((item) => item.key));
	const parents = new Map<string, string>();
	for (const item of next) {
		if (!item.dependsOn) continue;
		if (item.dependsOn === item.key) result.errors.push(`${item.key} 不能以自己为上级变量`);
		else if (!keys.has(item.dependsOn)) result.errors.push(`${item.key} 的上级变量 ${item.dependsOn} 不存在`);
		else parents.set(item.key, item.dependsOn);
	}
	for (const key of parents.keys()) {
		const cycle = cycleFrom(key, parents);
		if (cycle && cycle[0] === [...cycle.slice(0, -1)].sort()[0])
			result.errors.push(`上级变量形成循环：${cycle.join(" → ")}`);
	}
	if (result.errors.length > 0) return result;

	const used = findVariableReferences(components);
	for (const item of current) {
		if (!keys.has(item.key) && used.has(item.key)) {
			result.warnings.push(`删除的变量 ${item.key} 仍被组件引用，相关组件可能失效`);
		}
	}
	result.next = next;
	for (const change of diffScreenConfigs(screenOf(current), screenOf(next)).variableChanges) {
		const verb = change.changeType === "added" ? "新增" : change.changeType === "removed" ? "删除" : "修改";
		const fields = change.propertyChanges?.map((item) => item.path).join("、");
		result.changes.push(`${verb} ${change.key}${fields ? `（${fields}）` : ""}`);
	}
	const before = new Map(current.map((item) => [item.key, item.dependsOn ?? ""]));
	for (const item of next) {
		if (before.has(item.key) && before.get(item.key) !== (item.dependsOn ?? "")) {
			result.changes.push(`修改 ${item.key}（上级变量 ${before.get(item.key) || "无"} → ${item.dependsOn || "无"}）`);
		}
	}
	return result;
}
