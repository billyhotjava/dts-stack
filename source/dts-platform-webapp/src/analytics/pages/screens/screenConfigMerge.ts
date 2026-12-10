/**
 * Three-way merge for "import a new revision" (sprint108 F1). The rules are written down in
 * worklog/v2.2.3/sprint108/assets/01-合并规则与示例.md; section numbers below refer to that file.
 *
 * base = the file imported last time (null when there is none), local = the saved draft with the on-site changes,
 * incoming = the file being imported. All three have already gone through normalizeScreenConfig.
 */
import { classificationRank } from "@/utils/classification";
import { generateId } from "./ScreenContext";
import { buildComponentMap, buildVariableMap } from "./screenConfigDiff";
import type { ScreenComponent, ScreenConfig, ScreenGlobalVariable, ScreenPage } from "./types";

export const DATABASE_PLACEHOLDER = "{{DATABASE_ID}}";

export type MergeScope = "canvas" | "component" | "variable" | "page";
export type MergeCategory = "layout" | "look" | "data" | "interaction" | "other";
export type MergeDecision = "take-incoming" | "keep-local" | "conflict";
export type MergeItemKind = "property" | "added" | "removed-incoming" | "removed-local" | "type-changed" | "both-added";
export type MergeChoice = "local" | "incoming" | "both";

export interface MergeItem {
	/** `${scope}:${targetId}:${path}`; choices are keyed by it. */
	key: string;
	scope: MergeScope;
	/** Component id, variable key or page id; '' for the canvas. */
	targetId: string;
	targetName: string;
	/** '' means the whole object (added, removed, type changed). */
	path: string;
	category: MergeCategory;
	kind: MergeItemKind;
	base: unknown;
	local: unknown;
	incoming: unknown;
	decision: MergeDecision;
	/** Only on conflicts; missing when the user must choose (§10.1, different types). */
	defaultChoice?: "local" | "incoming";
	/** Only for components added on both sides with different types (§10.1). */
	allowKeepBoth?: boolean;
}

export interface MergeResult {
	hasBase: boolean;
	items: MergeItem[];
	counts: {
		takeIncoming: number;
		keepLocal: number;
		conflicts: number;
		added: number;
		removedIncoming: number;
		localOnly: number;
	};
	/** Components that still hold the database placeholder and need a database picked (§6). */
	pendingDatabaseBindings: string[];
	/** The screen uses exactly one database, so the placeholders are bound to it (§6). */
	autoDatabaseBinding?: { databaseId: number | string; componentIds: string[] };
	/** The file is marked above the manual classification floor; a notice only (§10.5). */
	classificationNotice?: { floor: string; incoming: string };
}

export class MergeInputError extends Error {
	constructor(message: string) {
		super(message);
		this.name = "MergeInputError";
	}
}

/* ---------- categories (§5) ---------- */

const CANVAS_KEYS = [
	"name",
	"description",
	"width",
	"height",
	"backgroundColor",
	"backgroundImage",
	"fontFamily",
	"theme",
	"customTheme",
	"carouselConfig",
	"v2Spec",
	"domainId",
] as const;
const CANVAS_LOOK_KEYS = new Set<string>([
	"name",
	"description",
	"backgroundColor",
	"backgroundImage",
	"fontFamily",
	"theme",
	"customTheme",
	"carouselConfig",
]);
const LAYOUT_KEYS = new Set([
	"x",
	"y",
	"width",
	"height",
	"zIndex",
	"rotation",
	"locked",
	"visible",
	"groupId",
	"parentContainerId",
]);
const INTERACTION_KEYS = new Set(["actions", "interaction", "drillDown"]);
/** config keys that decide what data is shown; everything else in config is look. */
const DATA_CONFIG_KEYS = new Set([
	"tasks",
	"ganttFields",
	"ganttStatusRules",
	"ganttDetailFields",
	"fieldMapping",
	"staticData",
	"data",
	"series",
	"xAxisData",
	"indicator",
	"options",
	"value",
	"valueField",
	"xAxisField",
	"categoryKey",
	"valueKey",
	"startKey",
	"endKey",
	"metricCode",
	"columns",
	"cardId",
	"sourceType",
	"hierarchyMode",
	"optionSourceMode",
	"valueSourceMode",
	"headerSourceMode",
	"dataOptionLabelField",
	"dataOptionValueField",
	"dataOptionMax",
]);
/** config keys that bind variables, drive visibility or navigate. */
const INTERACTION_CONFIG_KEYS = new Set([
	"variableKey",
	"startVariableKey",
	"endVariableKey",
	"targetVariableKey",
	"visibilityRuleEnabled",
	"visibilityVariableKey",
	"visibilityMatchMode",
	"visibilityMatchValues",
	"drillMode",
	"jumpUrlTemplate",
	"jumpOpenMode",
]);
const VARIABLE_DATA_KEYS = new Set(["type", "defaultValue", "dependsOn"]);
const PAGE_LOOK_KEYS = new Set(["name", "backgroundColor", "backgroundImage"]);
const DEFAULT_CHOICE: Record<MergeCategory, "local" | "incoming"> = {
	layout: "local",
	look: "local",
	data: "incoming",
	interaction: "incoming",
	other: "local",
};

export function categorizePath(scope: MergeScope, path: string): MergeCategory {
	if (!path) return "other";
	const [head, next] = path.split(".");
	switch (scope) {
		case "canvas":
			if (head === "width" || head === "height" || head === "v2Spec") return "layout";
			return CANVAS_LOOK_KEYS.has(head) ? "look" : "other";
		case "component":
			if (LAYOUT_KEYS.has(head)) return "layout";
			if (head === "name" || head === "style") return "look";
			if (head === "dataSource") return "data";
			if (INTERACTION_KEYS.has(head)) return "interaction";
			if (head === "config") {
				if (next === "responsiveGrid") return "layout";
				if (next && DATA_CONFIG_KEYS.has(next)) return "data";
				if (next && INTERACTION_CONFIG_KEYS.has(next)) return "interaction";
				return "look";
			}
			return "other";
		case "variable":
			if (head === "label" || head === "description") return "look";
			return VARIABLE_DATA_KEYS.has(head) ? "data" : "other";
		case "page":
			return PAGE_LOOK_KEYS.has(head) ? "look" : "other";
	}
}

/* ---------- comparison (§2, §3) ---------- */

function isPlainObject(value: unknown): value is Record<string, unknown> {
	return !!value && typeof value === "object" && !Array.isArray(value);
}

/** Deep equality that ignores key order and `_` keys; a missing key equals undefined, null is a value of its own. */
export function stableEqual(a: unknown, b: unknown): boolean {
	if (a === b) return true;
	if (Array.isArray(a) || Array.isArray(b)) {
		if (!Array.isArray(a) || !Array.isArray(b) || a.length !== b.length) return false;
		return a.every((item, index) => stableEqual(item, b[index]));
	}
	if (isPlainObject(a) && isPlainObject(b)) {
		for (const key of new Set([...Object.keys(a), ...Object.keys(b)])) {
			if (!key.startsWith("_") && !stableEqual(a[key], b[key])) return false;
		}
		return true;
	}
	return typeof a === "number" && typeof b === "number" && Number.isNaN(a) && Number.isNaN(b);
}

type PathVisitor = (path: string, base: unknown, local: unknown, incoming: unknown) => void;

/**
 * Visit every leaf path of the three values. Objects are walked key by key; arrays, primitives and null are leaves.
 * Where one side is an object and another is not, or a key contains a dot, the whole value at that path is a leaf.
 * `id` is skipped only at the root: it identifies the component/variable/page and is not a property.
 */
function walkPaths(base: unknown, local: unknown, incoming: unknown, path: string, visit: PathVisitor) {
	const values = [base, local, incoming];
	const objects = values.filter(isPlainObject);
	if (objects.length > 0 && values.every((value) => value === undefined || isPlainObject(value))) {
		const keys = new Set(objects.flatMap((value) => Object.keys(value)));
		if (![...keys].some((key) => key.includes("."))) {
			for (const key of keys) {
				if (key.startsWith("_") || (!path && key === "id")) continue;
				const pick = (value: unknown) => (isPlainObject(value) ? value[key] : undefined);
				walkPaths(pick(base), pick(local), pick(incoming), path ? `${path}.${key}` : key, visit);
			}
			return;
		}
	}
	visit(path, base, local, incoming);
}

function decide(hasBase: boolean, base: unknown, local: unknown, incoming: unknown): MergeDecision | null {
	if (!hasBase) return stableEqual(local, incoming) ? null : "conflict";
	const localChanged = !stableEqual(local, base);
	const incomingChanged = !stableEqual(incoming, base);
	if (!localChanged && !incomingChanged) return null;
	if (!localChanged) return "take-incoming";
	if (!incomingChanged) return "keep-local";
	return stableEqual(local, incoming) ? null : "conflict";
}

function getPath(target: unknown, path: string): unknown {
	if (!path) return target;
	let current = target;
	for (const segment of path.split(".")) {
		if (!isPlainObject(current)) return undefined;
		current = current[segment];
	}
	return current;
}

function clone<T>(value: T): T {
	// JSON round trip instead of structuredClone, which Chrome 95 lacks; screen configs are plain JSON.
	return value === undefined ? value : (JSON.parse(JSON.stringify(value)) as T);
}

function setPath(target: Record<string, unknown>, path: string, value: unknown) {
	const segments = path.split(".");
	let current = target;
	for (const segment of segments.slice(0, -1)) {
		if (!isPlainObject(current[segment])) current[segment] = {};
		current = current[segment] as Record<string, unknown>;
	}
	const last = segments[segments.length - 1];
	if (value === undefined) delete current[last];
	else current[last] = clone(value);
}

/* ---------- entities: components, variables, pages (§4, §10.1) ---------- */

interface EntityKind<T> {
	scope: Exclude<MergeScope, "canvas">;
	idOf: (entity: T) => string;
	nameOf: (entity: T) => string;
	typeOf?: (entity: T) => string;
	label: string;
}

const COMPONENTS: EntityKind<ScreenComponent> = {
	scope: "component",
	idOf: (component) => component.id,
	nameOf: (component) => component.name || component.id,
	typeOf: (component) => component.type,
	label: "组件 ID",
};
const VARIABLES: EntityKind<ScreenGlobalVariable> = {
	scope: "variable",
	idOf: (variable) => variable.key,
	nameOf: (variable) => variable.label || variable.key,
	label: "变量 key",
};
const PAGES: EntityKind<ScreenPage> = {
	scope: "page",
	idOf: (page) => page.id,
	nameOf: (page) => page.name || page.id,
	label: "页面 ID",
};

function entityMap<T>(kind: EntityKind<T>, list: T[]): Map<string, T> {
	if (kind.scope === "component") return buildComponentMap(list as ScreenComponent[]) as Map<string, T>;
	if (kind.scope === "variable") return buildVariableMap(list as ScreenGlobalVariable[]) as Map<string, T>;
	return new Map(list.map((entity) => [kind.idOf(entity), entity]));
}

function assertUnique<T>(kind: EntityKind<T>, list: T[], source: string) {
	const seen = new Set<string>();
	const duplicates = new Set<string>();
	for (const entity of list) {
		const id = kind.idOf(entity);
		if (seen.has(id)) duplicates.add(id);
		seen.add(id);
	}
	if (duplicates.size > 0) {
		throw new MergeInputError(`${source}里有重复的${kind.label}：${[...duplicates].join("、")}`);
	}
}

function mergeEntities<T>(
	kind: EntityKind<T>,
	baseList: T[] | null,
	localList: T[],
	incomingList: T[],
	items: MergeItem[],
) {
	const hasBase = baseList !== null;
	const baseMap = entityMap(kind, baseList ?? []);
	const localMap = entityMap(kind, localList);
	const incomingMap = entityMap(kind, incomingList);
	const ids = new Set([...incomingMap.keys(), ...localMap.keys(), ...baseMap.keys()]);
	const scope = kind.scope;

	for (const id of ids) {
		const base = baseMap.get(id);
		const local = localMap.get(id);
		const incoming = incomingMap.get(id);
		const sample = (local ?? incoming ?? base) as T;
		const push = (
			item: Omit<MergeItem, "key" | "scope" | "targetId" | "targetName" | "base" | "local" | "incoming"> & {
				base?: unknown;
				local?: unknown;
				incoming?: unknown;
			},
		) =>
			items.push({
				key: `${scope}:${id}:${item.path}`,
				scope,
				targetId: id,
				targetName: kind.nameOf(sample),
				base: item.path ? item.base : base,
				local: item.path ? item.local : local,
				incoming: item.path ? item.incoming : incoming,
				...item,
			});
		const whole = (kindName: MergeItemKind, decision: MergeDecision, defaultChoice?: "local" | "incoming") =>
			push({
				path: "",
				category: "other",
				kind: kindName,
				decision,
				...(decision === "conflict" && defaultChoice ? { defaultChoice } : {}),
			});

		const pushProperties = (threeWay: boolean, itemKind: MergeItemKind) =>
			walkPaths(base, local, incoming, "", (path, baseValue, localValue, incomingValue) => {
				const decision = decide(threeWay, baseValue, localValue, incomingValue);
				if (!decision) return;
				const category = categorizePath(scope, path);
				push({
					path,
					category,
					kind: itemKind,
					decision,
					base: baseValue,
					local: localValue,
					incoming: incomingValue,
					...(decision === "conflict" ? { defaultChoice: DEFAULT_CHOICE[category] } : {}),
				});
			});

		if (!local && !incoming) continue;
		if (!local) {
			if (!base) whole("added", "take-incoming");
			else if (stableEqual(incoming, base)) whole("removed-local", "keep-local");
			else whole("removed-local", "conflict", "local");
			continue;
		}
		if (!incoming) {
			if (!base) whole("added", "keep-local");
			else if (stableEqual(local, base)) whole("removed-incoming", "take-incoming");
			else whole("removed-incoming", "conflict", "local");
			continue;
		}
		if (hasBase && !base) {
			// §10.1: added on both sides with the same id.
			if (stableEqual(local, incoming)) continue;
			if (kind.typeOf && kind.typeOf(local) === kind.typeOf(incoming)) {
				pushProperties(false, "both-added");
			} else {
				push({
					path: "",
					category: "other",
					kind: "both-added",
					decision: "conflict",
					...(scope === "component" ? { allowKeepBoth: true } : {}),
				});
			}
			continue;
		}
		if (kind.typeOf && kind.typeOf(local) !== kind.typeOf(incoming)) {
			if (base && kind.typeOf(local) === kind.typeOf(base) && stableEqual(local, base)) {
				whole("type-changed", "take-incoming");
			} else if (base && kind.typeOf(incoming) === kind.typeOf(base) && stableEqual(incoming, base)) {
				whole("type-changed", "keep-local");
			} else {
				whole("type-changed", "conflict", "incoming");
			}
			continue;
		}
		pushProperties(hasBase, "property");
	}
}

/* ---------- database placeholder (§6) ---------- */

function visitDatabaseIds(value: unknown, visit: (holder: Record<string, unknown>) => void) {
	if (Array.isArray(value)) {
		for (const item of value) visitDatabaseIds(item, visit);
		return;
	}
	if (!isPlainObject(value)) return;
	if ("databaseId" in value) visit(value);
	for (const child of Object.values(value)) visitDatabaseIds(child, visit);
}

function allComponents(config: ScreenConfig): ScreenComponent[] {
	return [...config.components, ...(config.pages ?? []).flatMap((page) => page.components ?? [])];
}

/** The one database the screen queries, or undefined when it uses none or several. */
export function resolveSingleDatabase(config: ScreenConfig): number | string | undefined {
	const found = new Map<string, number | string>();
	visitDatabaseIds(allComponents(config), (holder) => {
		const value = holder.databaseId;
		const usable = (typeof value === "number" || typeof value === "string") && value !== DATABASE_PLACEHOLDER;
		if (usable && value !== "" && !found.has(String(value))) found.set(String(value), value);
	});
	return found.size === 1 ? [...found.values()][0] : undefined;
}

function componentsWithPlaceholder(config: ScreenConfig): string[] {
	return allComponents(config)
		.filter((component) => {
			let hit = false;
			visitDatabaseIds(component, (holder) => {
				if (holder.databaseId === DATABASE_PLACEHOLDER) hit = true;
			});
			return hit;
		})
		.map((component) => component.id);
}

/** Replace every {{DATABASE_ID}} of the screen, page components included; structured, never on text (§6, F1-T06). */
export function bindDatabasePlaceholders(config: ScreenConfig, databaseId: number | string) {
	visitDatabaseIds(allComponents(config), (holder) => {
		if (holder.databaseId === DATABASE_PLACEHOLDER) holder.databaseId = databaseId;
	});
}

/* ---------- public API ---------- */

export function mergeScreenConfigs(
	base: ScreenConfig | null,
	local: ScreenConfig,
	incoming: ScreenConfig,
): MergeResult {
	const sources: Array<[ScreenConfig | null, string]> = [
		[base, "底稿"],
		[local, "现场版"],
		[incoming, "新版文件"],
	];
	for (const [config, source] of sources) {
		if (!config) continue;
		assertUnique(COMPONENTS, config.components, source);
		assertUnique(VARIABLES, config.globalVariables ?? [], source);
		assertUnique(PAGES, config.pages ?? [], source);
	}

	const hasBase = base !== null;
	const items: MergeItem[] = [];
	for (const key of CANVAS_KEYS) {
		const baseValue = base?.[key];
		const decision = decide(hasBase, baseValue, local[key], incoming[key]);
		if (!decision) continue;
		const category = categorizePath("canvas", key);
		items.push({
			key: `canvas::${key}`,
			scope: "canvas",
			targetId: "",
			targetName: "画布",
			path: key,
			category,
			kind: "property",
			base: baseValue,
			local: local[key],
			incoming: incoming[key],
			decision,
			...(decision === "conflict" ? { defaultChoice: DEFAULT_CHOICE[category] } : {}),
		});
	}
	mergeEntities(COMPONENTS, base ? base.components : null, local.components, incoming.components, items);
	mergeEntities(
		VARIABLES,
		base ? (base.globalVariables ?? []) : null,
		local.globalVariables ?? [],
		incoming.globalVariables ?? [],
		items,
	);
	mergeEntities(PAGES, base ? (base.pages ?? []) : null, local.pages ?? [], incoming.pages ?? [], items);

	const count = (test: (item: MergeItem) => boolean) => items.filter(test).length;
	const result: MergeResult = {
		hasBase,
		items,
		counts: {
			takeIncoming: count(
				(item) => item.decision === "take-incoming" && item.kind !== "added" && item.kind !== "removed-incoming",
			),
			keepLocal: count((item) => item.decision === "keep-local" && item.kind !== "added"),
			conflicts: count((item) => item.decision === "conflict"),
			added: count((item) => item.kind === "added" && item.decision === "take-incoming"),
			removedIncoming: count((item) => item.kind === "removed-incoming" && item.decision === "take-incoming"),
			localOnly: count((item) => item.kind === "added" && item.decision === "keep-local"),
		},
		pendingDatabaseBindings: [],
	};

	// Which components would still carry the placeholder with the default choices (§6).
	const preview = applyItems(local, incoming, items, (item) => item.defaultChoice ?? "local");
	const unbound = componentsWithPlaceholder(preview);
	if (unbound.length > 0) {
		const single = resolveSingleDatabase(local);
		if (single !== undefined) result.autoDatabaseBinding = { databaseId: single, componentIds: unbound };
		else result.pendingDatabaseBindings = unbound;
	}

	const floorRank = classificationRank(local.classification) ?? -1;
	const incomingRank = classificationRank(incoming.classification);
	if (incoming.classification && incomingRank !== undefined && incomingRank > floorRank) {
		result.classificationNotice = { floor: local.classification ?? "", incoming: incoming.classification };
	}
	return result;
}

/** Choices that set every conflict of one category to the same side, for the batch buttons (§7). */
export function chooseCategory(
	result: MergeResult,
	category: MergeCategory,
	choice: "local" | "incoming",
): Record<string, MergeChoice> {
	return Object.fromEntries(
		result.items
			.filter((item) => item.decision === "conflict" && item.category === category && item.defaultChoice)
			.map((item) => [item.key, choice]),
	);
}

export function applyMergeChoices(
	local: ScreenConfig,
	incoming: ScreenConfig,
	result: MergeResult,
	choices: Record<string, MergeChoice>,
	databaseId?: number | string,
): ScreenConfig {
	const conflicts = result.items.filter((item) => item.decision === "conflict");
	const missing = conflicts.filter((item) => !choices[item.key] && !item.defaultChoice);
	if (missing.length > 0) {
		throw new MergeInputError(`还没有选择保留哪一个：${missing.map((item) => item.targetName).join("、")}`);
	}
	const invalid = conflicts.filter((item) => choices[item.key] === "both" && !item.allowKeepBoth);
	if (invalid.length > 0) {
		throw new MergeInputError(`只有组件能“两个都保留”：${invalid.map((item) => item.targetName).join("、")}`);
	}

	const merged = applyItems(
		local,
		incoming,
		result.items,
		(item) => choices[item.key] ?? item.defaultChoice ?? "local",
	);
	const database = databaseId ?? result.autoDatabaseBinding?.databaseId;
	if (database !== undefined && database !== "") bindDatabasePlaceholders(merged, database);
	const unbound = componentsWithPlaceholder(merged);
	if (unbound.length > 0) {
		throw new MergeInputError(`这些组件还没有选择查询数据库：${unbound.join("、")}`);
	}
	delete merged.classification;
	return merged;
}

function applyItems(
	local: ScreenConfig,
	incoming: ScreenConfig,
	items: MergeItem[],
	choose: (item: MergeItem) => MergeChoice,
): ScreenConfig {
	const merged = clone(local);
	const pick = (item: MergeItem): MergeChoice =>
		item.decision === "take-incoming" ? "incoming" : item.decision === "keep-local" ? "local" : choose(item);

	for (const item of items) {
		if (item.scope === "canvas" && pick(item) === "incoming") {
			setPath(merged as unknown as Record<string, unknown>, item.path, incoming[item.path as keyof ScreenConfig]);
		}
	}
	merged.components = applyEntityItems(COMPONENTS, local.components, incoming.components, items, pick);
	if (local.globalVariables || incoming.globalVariables) {
		merged.globalVariables = applyEntityItems(
			VARIABLES,
			local.globalVariables ?? [],
			incoming.globalVariables ?? [],
			items,
			pick,
		);
	}
	if (local.pages || incoming.pages) {
		merged.pages = applyEntityItems(PAGES, local.pages ?? [], incoming.pages ?? [], items, pick);
	}
	return merged;
}

function applyEntityItems<T>(
	kind: EntityKind<T>,
	localList: T[],
	incomingList: T[],
	items: MergeItem[],
	pick: (item: MergeItem) => MergeChoice,
): T[] {
	const incomingMap = entityMap(kind, incomingList);
	const present = new Map(localList.map((entity) => [kind.idOf(entity), clone(entity)]));
	const renamed = new Map<string, string>();

	for (const item of items) {
		if (item.scope !== kind.scope) continue;
		const id = item.targetId;
		const choice = pick(item);
		const fromIncoming = () => clone(incomingMap.get(id) as T);
		if (item.path) {
			if (choice === "incoming") {
				const target = present.get(id) as unknown as Record<string, unknown>;
				setPath(target, item.path, getPath(incomingMap.get(id), item.path));
			}
			continue;
		}
		switch (item.kind) {
			case "added":
			case "removed-local":
				if (choice === "incoming") present.set(id, fromIncoming());
				break;
			case "removed-incoming":
				if (choice === "incoming") present.delete(id);
				break;
			default:
				if (choice === "both") {
					// §10.1 keep both: the file's component keeps the id, the on-site one gets a new id and moves 20px.
					const localCopy = present.get(id) as unknown as ScreenComponent;
					const newId = generateId();
					present.set(newId, { ...localCopy, id: newId, x: localCopy.x + 20, y: localCopy.y + 20 } as T);
					renamed.set(newId, id);
					present.set(id, fromIncoming());
				} else if (choice === "incoming") {
					present.set(id, fromIncoming());
				}
		}
	}
	return orderEntities(incomingList.map(kind.idOf), localList.map(kind.idOf), present, renamed);
}

/** §4: the file's order first; on-site additions go after the entity that precedes them in the draft. */
function orderEntities<T>(
	incomingOrder: string[],
	localOrder: string[],
	present: Map<string, T>,
	renamed: Map<string, string>,
): T[] {
	const ordered = incomingOrder.filter((id) => present.has(id));
	for (const [newId, originalId] of renamed) {
		ordered.splice(ordered.indexOf(originalId) + 1, 0, newId);
	}
	localOrder.forEach((id, index) => {
		if (ordered.includes(id) || !present.has(id)) return;
		let anchor = -1;
		for (let previous = index - 1; previous >= 0 && anchor < 0; previous--) {
			anchor = ordered.indexOf(localOrder[previous]);
		}
		ordered.splice(anchor + 1, 0, id);
	});
	for (const id of present.keys()) {
		if (!ordered.includes(id)) ordered.push(id);
	}
	return ordered.map((id) => present.get(id) as T);
}
