/* Existing pure three-way merge and field labels. No backend requests. */
window.DTS_SCREEN_MERGE=(function(){const {classificationRank}=(function(){
                                                                                    

const CLASSIFICATION_LABELS_ZH                                      = {
	PUBLIC: "公开",
	INTERNAL: "内部",
	SECRET: "秘密",
	CONFIDENTIAL: "机密",
};

const CLASSIFICATION_LABELS_EN                                      = {
	PUBLIC: "Public",
	INTERNAL: "Internal",
	SECRET: "Secret",
	CONFIDENTIAL: "Confidential",
};

const CLASSIFICATION_ALIAS_MAP                                      = {
	"0": "PUBLIC",
	PUBLIC: "PUBLIC",
	DATA_PUBLIC: "PUBLIC",
	NON_SECRET: "PUBLIC",
	NONE_SECRET: "PUBLIC",
	NS: "PUBLIC",
	非密: "PUBLIC",
	公开: "PUBLIC",
	公开级: "PUBLIC",
	"1": "INTERNAL",
	INTERNAL: "INTERNAL",
	DATA_INTERNAL: "INTERNAL",
	GENERAL: "INTERNAL",
	一般: "INTERNAL",
	内部: "INTERNAL",
	内部级: "INTERNAL",
	"2": "SECRET",
	SECRET: "SECRET",
	DATA_SECRET: "SECRET",
	SECRET_LEVEL: "SECRET",
	IMPORTANT: "SECRET",
	重要: "SECRET",
	秘密: "SECRET",
	秘密级: "SECRET",
	// Legacy tokens from the BI publication path. SENSITIVE was never a separate level;
	// it is collapsed onto SECRET here to match SecurityLevelCatalog on the backend.
	SENSITIVE: "SECRET",
	DATA_SENSITIVE: "SECRET",
	敏感: "SECRET",
	敏感级: "SECRET",
	"3": "CONFIDENTIAL",
	CONFIDENTIAL: "CONFIDENTIAL",
	DATA_CONFIDENTIAL: "CONFIDENTIAL",
	CONFIDENTIAL_LEVEL: "CONFIDENTIAL",
	CORE: "CONFIDENTIAL",
	CORE_SECRET: "CONFIDENTIAL",
	核心: "CONFIDENTIAL",
	机密: "CONFIDENTIAL",
	机密级: "CONFIDENTIAL",
	TOP_SECRET: "CONFIDENTIAL",
	TOPSECRET: "CONFIDENTIAL",
	"TOP SECRET": "CONFIDENTIAL",
	"TOP-SECRET": "CONFIDENTIAL",
	DATA_TOP_SECRET: "CONFIDENTIAL",
};

                                                                             
                                        
	                          
	                                          
                                   
function normalizeClassification(
	value         ,
	...fallbackArgs                                        
)                                  {
	const resolvedFallback                                  = fallbackArgs.length ? fallbackArgs[0] : "INTERNAL";
	if (typeof value !== "string") {
		return resolvedFallback;
	}
	const raw = value.trim();
	if (!raw) {
		return resolvedFallback;
	}
	const upper = raw.toUpperCase();
	const upperNormalized = upper.replace(/[\s-]+/g, "_");
	const rawNormalized = raw.replace(/[\s-]+/g, "_");
	const candidates = new Set        ([raw, upper, upperNormalized, rawNormalized]);
	const pushWithoutDataPrefix = (key        ) => {
		if (key.startsWith("DATA_")) {
			candidates.add(key.slice(5));
		}
	};
	pushWithoutDataPrefix(upper);
	pushWithoutDataPrefix(upperNormalized);
	pushWithoutDataPrefix(rawNormalized);
	for (const candidate of candidates) {
		const matched = CLASSIFICATION_ALIAS_MAP[candidate];
		if (matched) {
			return matched;
		}
	}
	return resolvedFallback;
}

function classificationToLabelZh(value         , fallback         = CLASSIFICATION_LABELS_ZH.INTERNAL)         {
	const normalized = normalizeClassification(value);
	return normalized ? CLASSIFICATION_LABELS_ZH[normalized] : fallback;
}

function classificationToLabelEn(value         , fallback         = CLASSIFICATION_LABELS_EN.INTERNAL)         {
	const normalized = normalizeClassification(value);
	return normalized ? CLASSIFICATION_LABELS_EN[normalized] : fallback;
}

const CLASSIFICATION_RANK                                      = {
	PUBLIC: 0,
	INTERNAL: 1,
	SECRET: 2,
	CONFIDENTIAL: 3,
};

function classificationRank(value         )                     {
	const normalized = normalizeClassification(value, undefined);
	return normalized ? CLASSIFICATION_RANK[normalized] : undefined;
}

const FILE_CLASSIFICATION_KEYWORDS                                                    = [
	{ keyword: "机密", level: "CONFIDENTIAL" },
	{ keyword: "CONFIDENTIAL", level: "CONFIDENTIAL" },
	{ keyword: "秘密", level: "SECRET" },
	{ keyword: "SECRET", level: "SECRET" },
];

/**
 * SEC-001: Detect classification level from a file name.
 * Returns the highest detected level, or null if none found.
 */
function detectFileClassification(fileName         )                             {
	if (!fileName) return null;
	const upper = fileName.toUpperCase();
	let highest                             = null;
	for (const { keyword, level } of FILE_CLASSIFICATION_KEYWORDS) {
		if (upper.includes(keyword.toUpperCase())) {
			if (!highest || CLASSIFICATION_RANK[level] > CLASSIFICATION_RANK[highest]) {
				highest = level;
			}
		}
	}
	return highest;
}

/**
 * SEC-001: Check if a file can be uploaded in a non-secret module.
 * Returns an error message if rejected, null if allowed.
 */
function checkFileUploadClassification(
	fileName        ,
	isSecretModule         ,
	userClassificationRank         ,
)                {
	const detected = detectFileClassification(fileName);
	if (!detected) return null;
	const detectedRank = CLASSIFICATION_RANK[detected];
	if (!isSecretModule && detectedRank >= CLASSIFICATION_RANK.SECRET) {
		return `非密模块禁止上传涉密数据`;
	}
	if (isSecretModule && userClassificationRank != null && detectedRank > userClassificationRank) {
		return `您的密级不足，无法上传"${CLASSIFICATION_LABELS_ZH[detected]}"级别的附件`;
	}
	return null;
}

return {classificationRank};}());const {buildComponentMap,buildVariableMap}=(function(){
/**
 * Client-side ScreenConfig diff engine.
 * Provides component-level and property-level change tracking between two ScreenConfig snapshots.
 */
                                                                                   

/* ---------- public types ---------- */

                                 
                 
                      
                      
 

                                  
                        
                          
                          
                                                 
                                       
 

                                 
                
                   
                                                 
                                       
 

                                    
                            
                              
                               
                           
                              
                                 
 

                                   
                               
                                        
                                    
                                      
 

/* ---------- internal helpers ---------- */

const CANVAS_KEYS                                    = [
    'width', 'height', 'backgroundColor', 'backgroundImage', 'theme',
];

/** Keys to skip during deep diff (internal / transient state). */
function shouldSkipKey(key        )          {
    return key.startsWith('_') || key === 'id';
}

/** Shallow-equal for primitive values; for objects/arrays, always return false. */
function isPrimitiveEqual(a         , b         )          {
    if (a === b) return true;
    if (typeof a !== typeof b) return false;
    if (a == null && b == null) return true;
    // NaN === NaN should be true in diff context
    if (typeof a === 'number' && typeof b === 'number' && isNaN(a) && isNaN(b)) return true;
    return false;
}

/**
 * Recursively diff two values and collect property changes.
 * `prefix` is the dotted path to the current location.
 */
function deepDiff(oldVal         , newVal         , prefix        , out                  )       {
    if (isPrimitiveEqual(oldVal, newVal)) return;

    // Both are arrays
    if (Array.isArray(oldVal) && Array.isArray(newVal)) {
        const maxLen = Math.max(oldVal.length, newVal.length);
        if (maxLen > 50) {
            // For very large arrays, just record top-level change
            out.push({ path: prefix, oldValue: `[${oldVal.length} items]`, newValue: `[${newVal.length} items]` });
            return;
        }
        for (let i = 0; i < maxLen; i++) {
            deepDiff(
                i < oldVal.length ? oldVal[i] : undefined,
                i < newVal.length ? newVal[i] : undefined,
                `${prefix}[${i}]`,
                out,
            );
        }
        return;
    }

    // Both are plain objects
    if (oldVal && newVal && typeof oldVal === 'object' && typeof newVal === 'object'
        && !Array.isArray(oldVal) && !Array.isArray(newVal)) {
        const oldObj = oldVal                           ;
        const newObj = newVal                           ;
        const allKeys = new Set([...Object.keys(oldObj), ...Object.keys(newObj)]);
        for (const key of allKeys) {
            if (shouldSkipKey(key)) continue;
            const childPath = prefix ? `${prefix}.${key}` : key;
            deepDiff(oldObj[key], newObj[key], childPath, out);
        }
        return;
    }

    // Leaf-level difference
    out.push({ path: prefix, oldValue: oldVal, newValue: newVal });
}

/**
 * Build a lookup map of components by id.
 */
function buildComponentMap(components                   )                               {
    const map = new Map                         ();
    for (const c of components) {
        map.set(c.id, c);
    }
    return map;
}

/**
 * Build a lookup map of global variables by key.
 */
function buildVariableMap(variables                        )                                    {
    const map = new Map                              ();
    for (const v of variables) {
        map.set(v.key, v);
    }
    return map;
}

/* ---------- public API ---------- */

/**
 * Compute a detailed diff between two ScreenConfig snapshots.
 *
 * `oldConfig` = the earlier version (e.g. v1).
 * `newConfig` = the later version (e.g. v2).
 */
function diffScreenConfigs(
    oldConfig                                 ,
    newConfig                                 ,
)                   {
    const oldComps = oldConfig?.components ?? [];
    const newComps = newConfig?.components ?? [];
    const oldVars = oldConfig?.globalVariables ?? [];
    const newVars = newConfig?.globalVariables ?? [];

    const oldCompMap = buildComponentMap(oldComps);
    const newCompMap = buildComponentMap(newComps);
    const oldVarMap = buildVariableMap(oldVars);
    const newVarMap = buildVariableMap(newVars);

    /* --- Component changes --- */
    const componentChanges                    = [];

    // Added components (in new but not in old)
    for (const [id, comp] of newCompMap) {
        if (!oldCompMap.has(id)) {
            componentChanges.push({
                componentId: id,
                componentName: comp.name,
                componentType: comp.type,
                changeType: 'added',
            });
        }
    }

    // Removed components (in old but not in new)
    for (const [id, comp] of oldCompMap) {
        if (!newCompMap.has(id)) {
            componentChanges.push({
                componentId: id,
                componentName: comp.name,
                componentType: comp.type,
                changeType: 'removed',
            });
        }
    }

    // Modified components (in both, but differ)
    let totalPropertyChanges = 0;
    for (const [id, oldComp] of oldCompMap) {
        const newComp = newCompMap.get(id);
        if (!newComp) continue;

        const propChanges                   = [];
        // Compare top-level component fields
        const topFields                               = [
            'name', 'type', 'x', 'y', 'width', 'height',
            'zIndex', 'locked', 'visible', 'groupId', 'parentContainerId',
        ];
        for (const field of topFields) {
            deepDiff(
                (oldComp                                      )[field],
                (newComp                                      )[field],
                field,
                propChanges,
            );
        }
        // Compare config
        deepDiff(oldComp.config, newComp.config, 'config', propChanges);
        // Compare dataSource
        deepDiff(oldComp.dataSource, newComp.dataSource, 'dataSource', propChanges);
        // Compare interaction
        deepDiff(oldComp.interaction, newComp.interaction, 'interaction', propChanges);
        // Compare drillDown
        deepDiff(oldComp.drillDown, newComp.drillDown, 'drillDown', propChanges);

        if (propChanges.length > 0) {
            componentChanges.push({
                componentId: id,
                componentName: newComp.name,
                componentType: newComp.type,
                changeType: 'modified',
                propertyChanges: propChanges,
            });
            totalPropertyChanges += propChanges.length;
        }
    }

    /* --- Canvas changes --- */
    const canvasChanges                   = [];
    for (const key of CANVAS_KEYS) {
        const oldVal = oldConfig ? (oldConfig                                      )[key] : undefined;
        const newVal = newConfig ? (newConfig                                      )[key] : undefined;
        deepDiff(oldVal, newVal, key, canvasChanges);
    }

    /* --- Variable changes --- */
    const variableChanges                   = [];
    for (const [key, newVar] of newVarMap) {
        if (!oldVarMap.has(key)) {
            variableChanges.push({ key, label: newVar.label, changeType: 'added' });
        }
    }
    for (const [key, oldVar] of oldVarMap) {
        if (!newVarMap.has(key)) {
            variableChanges.push({ key, label: oldVar.label, changeType: 'removed' });
        }
    }
    for (const [key, oldVar] of oldVarMap) {
        const newVar = newVarMap.get(key);
        if (!newVar) continue;
        const changes                   = [];
        deepDiff(
            { label: oldVar.label, type: oldVar.type, defaultValue: oldVar.defaultValue, description: oldVar.description },
            { label: newVar.label, type: newVar.type, defaultValue: newVar.defaultValue, description: newVar.description },
            '',
            changes,
        );
        if (changes.length > 0) {
            variableChanges.push({ key, label: newVar.label, changeType: 'modified', propertyChanges: changes });
        }
    }

    /* --- Summary --- */
    const added = componentChanges.filter(c => c.changeType === 'added').length;
    const removed = componentChanges.filter(c => c.changeType === 'removed').length;
    const modified = componentChanges.filter(c => c.changeType === 'modified').length;

    return {
        summary: {
            componentsAdded: added,
            componentsRemoved: removed,
            componentsModified: modified,
            canvasChanged: canvasChanges.length > 0,
            variablesChanged: variableChanges.length > 0,
            totalPropertyChanges,
        },
        componentChanges,
        canvasChanges,
        variableChanges,
    };
}

/**
 * Format a diff result into a human-readable text summary.
 */
function formatDiffSummary(diff                  )         {
    const { summary } = diff;
    const parts           = [];
    if (summary.componentsAdded > 0) parts.push(`新增 ${summary.componentsAdded} 组件`);
    if (summary.componentsRemoved > 0) parts.push(`删除 ${summary.componentsRemoved} 组件`);
    if (summary.componentsModified > 0) parts.push(`修改 ${summary.componentsModified} 组件`);
    if (summary.canvasChanged) parts.push('画布属性变化');
    if (summary.variablesChanged) parts.push('全局变量变化');
    return parts.length > 0 ? parts.join(', ') : '无变化';
}

/**
 * Truncate a value for display purposes.
 */
function formatDiffValue(value         , maxLen = 60)         {
    if (value === undefined) return '(未定义)';
    if (value === null) return '(null)';
    if (typeof value === 'string') {
        return value.length > maxLen ? value.slice(0, maxLen) + '...' : value;
    }
    if (typeof value === 'number' || typeof value === 'boolean') {
        return String(value);
    }
    const json = JSON.stringify(value);
    return json.length > maxLen ? json.slice(0, maxLen) + '...' : json;
}

return {buildComponentMap,buildVariableMap,diffScreenConfigs,formatDiffValue};}());
function generateId(prefix = 'comp')         {
    return `${prefix}_${crypto.randomUUID().replace(/-/g, '').slice(0, 16)}`;
}


/**
 * Three-way merge for "import a new revision" (sprint108 F1). The rules are written down in
 * worklog/v2.2.3/sprint108/assets/01-合并规则与示例.md; section numbers below refer to that file.
 *
 * base = the file imported last time (null when there is none), local = the saved draft with the on-site changes,
 * incoming = the file being imported. All three have already gone through normalizeScreenConfig.
 */



const DATABASE_PLACEHOLDER = "{{DATABASE_ID}}";

                                                                      
                                                                                 
                                                                        
                                                                                                                        
                                                        

                            
	                                                               
	            
	                  
	                                                                
	                 
	                   
	                                                                
	             
	                        
	                    
	              
	               
	                  
	                        
	                                                                                     
	                                     
	                                                                            
	                        
 

                              
	                 
	                   
	         
		                     
		                  
		                  
		              
		                        
		                  
	  
	                                                                                           
	                                  
	                                                                                      
	                                                                              
	                                                                                       
	                                                           
 

class MergeInputError extends Error {
	constructor(message        ) {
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
	"domainId",
]         ;
const CANVAS_LOOK_KEYS = new Set        ([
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
const DEFAULT_CHOICE                                              = {
	layout: "local",
	look: "local",
	data: "incoming",
	interaction: "incoming",
	other: "local",
};

function categorizePath(scope            , path        )                {
	if (!path) return "other";
	const [head, next] = path.split(".");
	switch (scope) {
		case "canvas":
			if (head === "width" || head === "height") return "layout";
			return CANVAS_LOOK_KEYS.has(head) ? "look" : "other";
		case "component":
			if (LAYOUT_KEYS.has(head)) return "layout";
			if (head === "name" || head === "style") return "look";
			if (head === "dataSource") return "data";
			if (INTERACTION_KEYS.has(head)) return "interaction";
			if (head === "config") {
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

function isPlainObject(value         )                                   {
	return !!value && typeof value === "object" && !Array.isArray(value);
}

/** Deep equality that ignores key order and `_` keys; a missing key equals undefined, null is a value of its own. */
function stableEqual(a         , b         )          {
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

                                                                                            

/**
 * Visit every leaf path of the three values. Objects are walked key by key; arrays, primitives and null are leaves.
 * Where one side is an object and another is not, or a key contains a dot, the whole value at that path is a leaf.
 * `id` is skipped only at the root: it identifies the component/variable/page and is not a property.
 */
function walkPaths(base         , local         , incoming         , path        , visit             ) {
	const values = [base, local, incoming];
	const objects = values.filter(isPlainObject);
	if (objects.length > 0 && values.every((value) => value === undefined || isPlainObject(value))) {
		const keys = new Set(objects.flatMap((value) => Object.keys(value)));
		if (![...keys].some((key) => key.includes("."))) {
			for (const key of keys) {
				if (key.startsWith("_") || (!path && key === "id")) continue;
				const pick = (value         ) => (isPlainObject(value) ? value[key] : undefined);
				walkPaths(pick(base), pick(local), pick(incoming), path ? `${path}.${key}` : key, visit);
			}
			return;
		}
	}
	visit(path, base, local, incoming);
}

function decide(hasBase         , base         , local         , incoming         )                       {
	if (!hasBase) return stableEqual(local, incoming) ? null : "conflict";
	const localChanged = !stableEqual(local, base);
	const incomingChanged = !stableEqual(incoming, base);
	if (!localChanged && !incomingChanged) return null;
	if (!localChanged) return "take-incoming";
	if (!incomingChanged) return "keep-local";
	return stableEqual(local, incoming) ? null : "conflict";
}

function getPath(target         , path        )          {
	if (!path) return target;
	let current = target;
	for (const segment of path.split(".")) {
		if (!isPlainObject(current)) return undefined;
		current = current[segment];
	}
	return current;
}

function clone   (value   )    {
	// JSON round trip instead of structuredClone, which Chrome 95 lacks; screen configs are plain JSON.
	return value === undefined ? value : (JSON.parse(JSON.stringify(value))     );
}

function setPath(target                         , path        , value         ) {
	const segments = path.split(".");
	let current = target;
	for (const segment of segments.slice(0, -1)) {
		if (!isPlainObject(current[segment])) current[segment] = {};
		current = current[segment]                           ;
	}
	const last = segments[segments.length - 1];
	if (value === undefined) delete current[last];
	else current[last] = clone(value);
}

/* ---------- entities: components, variables, pages (§4, §10.1) ---------- */

                         
	                                     
	                            
	                              
	                               
	              
 

const COMPONENTS                              = {
	scope: "component",
	idOf: (component) => component.id,
	nameOf: (component) => component.name || component.id,
	typeOf: (component) => component.type,
	label: "组件 ID",
};
const VARIABLES                                   = {
	scope: "variable",
	idOf: (variable) => variable.key,
	nameOf: (variable) => variable.label || variable.key,
	label: "变量 key",
};
const PAGES                         = {
	scope: "page",
	idOf: (page) => page.id,
	nameOf: (page) => page.name || page.id,
	label: "页面 ID",
};

function entityMap   (kind               , list     )                 {
	if (kind.scope === "component") return buildComponentMap(list                     )                  ;
	if (kind.scope === "variable") return buildVariableMap(list                          )                  ;
	return new Map(list.map((entity) => [kind.idOf(entity), entity]));
}

function assertUnique   (kind               , list     , source        ) {
	const seen = new Set        ();
	const duplicates = new Set        ();
	for (const entity of list) {
		const id = kind.idOf(entity);
		if (seen.has(id)) duplicates.add(id);
		seen.add(id);
	}
	if (duplicates.size > 0) {
		throw new MergeInputError(`${source}里有重复的${kind.label}：${[...duplicates].join("、")}`);
	}
}

function mergeEntities   (
	kind               ,
	baseList            ,
	localList     ,
	incomingList     ,
	items             ,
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
		const sample = (local ?? incoming ?? base)     ;
		const push = (
			item                                                                                                  
				               
				                
				                   
			 ,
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
		const whole = (kindName               , decision               , defaultChoice                       ) =>
			push({
				path: "",
				category: "other",
				kind: kindName,
				decision,
				...(decision === "conflict" && defaultChoice ? { defaultChoice } : {}),
			});

		const pushProperties = (threeWay         , itemKind               ) =>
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

function visitDatabaseIds(value         , visit                                           ) {
	if (Array.isArray(value)) {
		for (const item of value) visitDatabaseIds(item, visit);
		return;
	}
	if (!isPlainObject(value)) return;
	if ("databaseId" in value) visit(value);
	for (const child of Object.values(value)) visitDatabaseIds(child, visit);
}

function allComponents(config              )                    {
	return [...config.components, ...(config.pages ?? []).flatMap((page) => page.components ?? [])];
}

/** The one database the screen queries, or undefined when it uses none or several. */
function resolveSingleDatabase(config              )                              {
	const found = new Map                         ();
	visitDatabaseIds(allComponents(config), (holder) => {
		const value = holder.databaseId;
		const usable = (typeof value === "number" || typeof value === "string") && value !== DATABASE_PLACEHOLDER;
		if (usable && value !== "" && !found.has(String(value))) found.set(String(value), value);
	});
	return found.size === 1 ? [...found.values()][0] : undefined;
}

function componentsWithPlaceholder(config              )           {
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
function bindDatabasePlaceholders(config              , databaseId                 ) {
	visitDatabaseIds(allComponents(config), (holder) => {
		if (holder.databaseId === DATABASE_PLACEHOLDER) holder.databaseId = databaseId;
	});
}

/* ---------- public API ---------- */

function mergeScreenConfigs(
	base                     ,
	local              ,
	incoming              ,
)              {
	const sources                                       = [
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
	const items              = [];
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

	const count = (test                              ) => items.filter(test).length;
	const result              = {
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
function chooseCategory(
	result             ,
	category               ,
	choice                      ,
)                              {
	return Object.fromEntries(
		result.items
			.filter((item) => item.decision === "conflict" && item.category === category && item.defaultChoice)
			.map((item) => [item.key, choice]),
	);
}

function applyMergeChoices(
	local              ,
	incoming              ,
	result             ,
	choices                             ,
	databaseId                  ,
)               {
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
	local              ,
	incoming              ,
	items             ,
	choose                                  ,
)               {
	const merged = clone(local);
	const pick = (item           )              =>
		item.decision === "take-incoming" ? "incoming" : item.decision === "keep-local" ? "local" : choose(item);

	for (const item of items) {
		if (item.scope === "canvas" && pick(item) === "incoming") {
			setPath(merged                                      , item.path, incoming[item.path                      ]);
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

function applyEntityItems   (
	kind               ,
	localList     ,
	incomingList     ,
	items             ,
	pick                                  ,
)      {
	const incomingMap = entityMap(kind, incomingList);
	const present = new Map(localList.map((entity) => [kind.idOf(entity), clone(entity)]));
	const renamed = new Map                ();

	for (const item of items) {
		if (item.scope !== kind.scope) continue;
		const id = item.targetId;
		const choice = pick(item);
		const fromIncoming = () => clone(incomingMap.get(id)     );
		if (item.path) {
			if (choice === "incoming") {
				const target = present.get(id)                                      ;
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
					const localCopy = present.get(id)                              ;
					const newId = generateId();
					present.set(newId, { ...localCopy, id: newId, x: localCopy.x + 20, y: localCopy.y + 20 }     );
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
function orderEntities   (
	incomingOrder          ,
	localOrder          ,
	present                ,
	renamed                     ,
)      {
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
	return ordered.map((id) => present.get(id)     );
}

return {mergeScreenConfigs,applyMergeChoices,chooseCategory,MergeInputError};}());
window.DTS_SCREEN_MERGE_LABELS=(function(){const {GANTT_FIELD_LABELS}=window.DTS_SCREEN_GANTT;const COMPONENT_CONFIG_SCHEMAS=Object.fromEntries(window.DTS_SCREEN_CATALOG.schemas.map(s=>[s.type,s]));


/** Display names for the import merge drawer (sprint108 F1-T03). */
const CATEGORY_LABELS                                = {
	layout: "位置大小",
	look: "外观文字",
	data: "数据",
	interaction: "交互",
	other: "其他",
};

const COMPONENT_KEYS                         = {
	x: "横向位置",
	y: "纵向位置",
	width: "宽度",
	height: "高度",
	zIndex: "图层",
	rotation: "旋转",
	locked: "锁定",
	visible: "显示",
	groupId: "分组",
	parentContainerId: "所属容器",
	name: "名称",
	type: "类型",
	actions: "点击动作",
	interaction: "联动",
	drillDown: "下钻",
	"dataSource.type": "数据源类型",
	"dataSource.sqlConfig.query": "SQL",
	"dataSource.sqlConfig.databaseId": "查询数据库",
	"dataSource.sqlConfig.parameterBindings": "SQL 参数",
};
const CANVAS_KEYS                         = {
	name: "大屏名称",
	description: "说明",
	width: "画布宽度",
	height: "画布高度",
	backgroundColor: "背景色",
	backgroundImage: "背景图",
	fontFamily: "字体",
	theme: "主题",
	customTheme: "自定义主题",
	carouselConfig: "轮播",
	domainId: "所属域",
};
const VARIABLE_KEYS                         = {
	label: "显示名",
	description: "说明",
	type: "类型",
	defaultValue: "默认值",
	dependsOn: "上级变量",
};
const PAGE_KEYS                         = {
	name: "页面名称",
	backgroundColor: "背景色",
	backgroundImage: "背景图",
	components: "页面组件",
};
const WHOLE                                     = {
	canvas: "画布",
	component: "整个组件",
	variable: "整个变量",
	page: "整个页面",
};

function configLabel(type                    , key        )                     {
	const schema = type ? COMPONENT_CONFIG_SCHEMAS[type                 ] : undefined;
	return schema?.fields.find((field) => field.key === key)?.label;
}

/** "类别·中文名"; falls back to the path when no label is known. */
function mergeItemLabel(item           , componentType         )         {
	if (!item.path) return WHOLE[item.scope];
	let name                    ;
	if (item.scope === "canvas") name = CANVAS_KEYS[item.path];
	else if (item.scope === "variable") name = VARIABLE_KEYS[item.path];
	else if (item.scope === "page") name = PAGE_KEYS[item.path];
	else if (item.path.startsWith("config.ganttFields.")) {
		const field = item.path.slice("config.ganttFields.".length)                 ;
		name = `字段对应·${GANTT_FIELD_LABELS[field] ?? field}`;
	} else if (item.path.startsWith("config.")) name = configLabel(componentType, item.path.slice("config.".length));
	else name = COMPONENT_KEYS[item.path] ?? COMPONENT_KEYS[item.path.split(".")[0]];
	return `${CATEGORY_LABELS[item.category]}·${name ?? item.path}`;
}

return {CATEGORY_LABELS,mergeItemLabel};}());
window.DTS_SCREEN_DIFF=(function(){
/**
 * Client-side ScreenConfig diff engine.
 * Provides component-level and property-level change tracking between two ScreenConfig snapshots.
 */
                                                                                   

/* ---------- public types ---------- */

                                 
                 
                      
                      
 

                                  
                        
                          
                          
                                                 
                                       
 

                                 
                
                   
                                                 
                                       
 

                                    
                            
                              
                               
                           
                              
                                 
 

                                   
                               
                                        
                                    
                                      
 

/* ---------- internal helpers ---------- */

const CANVAS_KEYS                                    = [
    'width', 'height', 'backgroundColor', 'backgroundImage', 'theme',
];

/** Keys to skip during deep diff (internal / transient state). */
function shouldSkipKey(key        )          {
    return key.startsWith('_') || key === 'id';
}

/** Shallow-equal for primitive values; for objects/arrays, always return false. */
function isPrimitiveEqual(a         , b         )          {
    if (a === b) return true;
    if (typeof a !== typeof b) return false;
    if (a == null && b == null) return true;
    // NaN === NaN should be true in diff context
    if (typeof a === 'number' && typeof b === 'number' && isNaN(a) && isNaN(b)) return true;
    return false;
}

/**
 * Recursively diff two values and collect property changes.
 * `prefix` is the dotted path to the current location.
 */
function deepDiff(oldVal         , newVal         , prefix        , out                  )       {
    if (isPrimitiveEqual(oldVal, newVal)) return;

    // Both are arrays
    if (Array.isArray(oldVal) && Array.isArray(newVal)) {
        const maxLen = Math.max(oldVal.length, newVal.length);
        if (maxLen > 50) {
            // For very large arrays, just record top-level change
            out.push({ path: prefix, oldValue: `[${oldVal.length} items]`, newValue: `[${newVal.length} items]` });
            return;
        }
        for (let i = 0; i < maxLen; i++) {
            deepDiff(
                i < oldVal.length ? oldVal[i] : undefined,
                i < newVal.length ? newVal[i] : undefined,
                `${prefix}[${i}]`,
                out,
            );
        }
        return;
    }

    // Both are plain objects
    if (oldVal && newVal && typeof oldVal === 'object' && typeof newVal === 'object'
        && !Array.isArray(oldVal) && !Array.isArray(newVal)) {
        const oldObj = oldVal                           ;
        const newObj = newVal                           ;
        const allKeys = new Set([...Object.keys(oldObj), ...Object.keys(newObj)]);
        for (const key of allKeys) {
            if (shouldSkipKey(key)) continue;
            const childPath = prefix ? `${prefix}.${key}` : key;
            deepDiff(oldObj[key], newObj[key], childPath, out);
        }
        return;
    }

    // Leaf-level difference
    out.push({ path: prefix, oldValue: oldVal, newValue: newVal });
}

/**
 * Build a lookup map of components by id.
 */
function buildComponentMap(components                   )                               {
    const map = new Map                         ();
    for (const c of components) {
        map.set(c.id, c);
    }
    return map;
}

/**
 * Build a lookup map of global variables by key.
 */
function buildVariableMap(variables                        )                                    {
    const map = new Map                              ();
    for (const v of variables) {
        map.set(v.key, v);
    }
    return map;
}

/* ---------- public API ---------- */

/**
 * Compute a detailed diff between two ScreenConfig snapshots.
 *
 * `oldConfig` = the earlier version (e.g. v1).
 * `newConfig` = the later version (e.g. v2).
 */
function diffScreenConfigs(
    oldConfig                                 ,
    newConfig                                 ,
)                   {
    const oldComps = oldConfig?.components ?? [];
    const newComps = newConfig?.components ?? [];
    const oldVars = oldConfig?.globalVariables ?? [];
    const newVars = newConfig?.globalVariables ?? [];

    const oldCompMap = buildComponentMap(oldComps);
    const newCompMap = buildComponentMap(newComps);
    const oldVarMap = buildVariableMap(oldVars);
    const newVarMap = buildVariableMap(newVars);

    /* --- Component changes --- */
    const componentChanges                    = [];

    // Added components (in new but not in old)
    for (const [id, comp] of newCompMap) {
        if (!oldCompMap.has(id)) {
            componentChanges.push({
                componentId: id,
                componentName: comp.name,
                componentType: comp.type,
                changeType: 'added',
            });
        }
    }

    // Removed components (in old but not in new)
    for (const [id, comp] of oldCompMap) {
        if (!newCompMap.has(id)) {
            componentChanges.push({
                componentId: id,
                componentName: comp.name,
                componentType: comp.type,
                changeType: 'removed',
            });
        }
    }

    // Modified components (in both, but differ)
    let totalPropertyChanges = 0;
    for (const [id, oldComp] of oldCompMap) {
        const newComp = newCompMap.get(id);
        if (!newComp) continue;

        const propChanges                   = [];
        // Compare top-level component fields
        const topFields                               = [
            'name', 'type', 'x', 'y', 'width', 'height',
            'zIndex', 'locked', 'visible', 'groupId', 'parentContainerId',
        ];
        for (const field of topFields) {
            deepDiff(
                (oldComp                                      )[field],
                (newComp                                      )[field],
                field,
                propChanges,
            );
        }
        // Compare config
        deepDiff(oldComp.config, newComp.config, 'config', propChanges);
        // Compare dataSource
        deepDiff(oldComp.dataSource, newComp.dataSource, 'dataSource', propChanges);
        // Compare interaction
        deepDiff(oldComp.interaction, newComp.interaction, 'interaction', propChanges);
        // Compare drillDown
        deepDiff(oldComp.drillDown, newComp.drillDown, 'drillDown', propChanges);

        if (propChanges.length > 0) {
            componentChanges.push({
                componentId: id,
                componentName: newComp.name,
                componentType: newComp.type,
                changeType: 'modified',
                propertyChanges: propChanges,
            });
            totalPropertyChanges += propChanges.length;
        }
    }

    /* --- Canvas changes --- */
    const canvasChanges                   = [];
    for (const key of CANVAS_KEYS) {
        const oldVal = oldConfig ? (oldConfig                                      )[key] : undefined;
        const newVal = newConfig ? (newConfig                                      )[key] : undefined;
        deepDiff(oldVal, newVal, key, canvasChanges);
    }

    /* --- Variable changes --- */
    const variableChanges                   = [];
    for (const [key, newVar] of newVarMap) {
        if (!oldVarMap.has(key)) {
            variableChanges.push({ key, label: newVar.label, changeType: 'added' });
        }
    }
    for (const [key, oldVar] of oldVarMap) {
        if (!newVarMap.has(key)) {
            variableChanges.push({ key, label: oldVar.label, changeType: 'removed' });
        }
    }
    for (const [key, oldVar] of oldVarMap) {
        const newVar = newVarMap.get(key);
        if (!newVar) continue;
        const changes                   = [];
        deepDiff(
            { label: oldVar.label, type: oldVar.type, defaultValue: oldVar.defaultValue, description: oldVar.description },
            { label: newVar.label, type: newVar.type, defaultValue: newVar.defaultValue, description: newVar.description },
            '',
            changes,
        );
        if (changes.length > 0) {
            variableChanges.push({ key, label: newVar.label, changeType: 'modified', propertyChanges: changes });
        }
    }

    /* --- Summary --- */
    const added = componentChanges.filter(c => c.changeType === 'added').length;
    const removed = componentChanges.filter(c => c.changeType === 'removed').length;
    const modified = componentChanges.filter(c => c.changeType === 'modified').length;

    return {
        summary: {
            componentsAdded: added,
            componentsRemoved: removed,
            componentsModified: modified,
            canvasChanged: canvasChanges.length > 0,
            variablesChanged: variableChanges.length > 0,
            totalPropertyChanges,
        },
        componentChanges,
        canvasChanges,
        variableChanges,
    };
}

/**
 * Format a diff result into a human-readable text summary.
 */
function formatDiffSummary(diff                  )         {
    const { summary } = diff;
    const parts           = [];
    if (summary.componentsAdded > 0) parts.push(`新增 ${summary.componentsAdded} 组件`);
    if (summary.componentsRemoved > 0) parts.push(`删除 ${summary.componentsRemoved} 组件`);
    if (summary.componentsModified > 0) parts.push(`修改 ${summary.componentsModified} 组件`);
    if (summary.canvasChanged) parts.push('画布属性变化');
    if (summary.variablesChanged) parts.push('全局变量变化');
    return parts.length > 0 ? parts.join(', ') : '无变化';
}

/**
 * Truncate a value for display purposes.
 */
function formatDiffValue(value         , maxLen = 60)         {
    if (value === undefined) return '(未定义)';
    if (value === null) return '(null)';
    if (typeof value === 'string') {
        return value.length > maxLen ? value.slice(0, maxLen) + '...' : value;
    }
    if (typeof value === 'number' || typeof value === 'boolean') {
        return String(value);
    }
    const json = JSON.stringify(value);
    return json.length > maxLen ? json.slice(0, maxLen) + '...' : json;
}

return {buildComponentMap,buildVariableMap,diffScreenConfigs,formatDiffValue};}());
window.DTS_SCREEN_MERGE_META={"source_files_sha256":{"source/dts-platform-webapp/src/utils/classification.ts":"92f3a2178ccf56a5532d3cd7d49d4f547e3f6eda99f27ba9992aaebb8bd103f3","source/dts-platform-webapp/src/analytics/pages/screens/screenConfigDiff.ts":"b362ef2c5d9a322e03d81acc16ea92102e8be4700bab9db437c9180057889395","source/dts-platform-webapp/src/analytics/pages/screens/ScreenContext.tsx":"3e3dae09c90914a29e8a0892350a94c3c63ad5fb228573632467b98fd10d8720","source/dts-platform-webapp/src/analytics/pages/screens/screenConfigMerge.ts":"fc86fc382ffb03cbb8dbab2edc72a850f67883c91852feac097ca5a1112cc82f","source/dts-platform-webapp/src/analytics/pages/screens/importMergeLabels.ts":"a9b7b90ce9fc3ac8b873d6e5cf1709e965773e4c3b6fb1878d7dbb50484748bd"},"scope":"Existing pure merge and diff rules; ID generation uses existing crypto.randomUUID; no real import records, data classification or persistence"};
