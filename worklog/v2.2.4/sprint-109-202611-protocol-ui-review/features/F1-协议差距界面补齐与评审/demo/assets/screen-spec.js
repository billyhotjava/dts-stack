/* Generated from existing pure screen validation. No product API client is included. */
window.DTS_SCREEN_SPEC=(function(){'use strict';
var graph=(function(){                                                             

function trim(value         )         {
    return typeof value === 'string' ? value.trim() : '';
}

function consumeVariables(component                 )           {
    const dataSource = component.dataSource;
    if (!dataSource) return [];
    const sourceType = trim((dataSource                           ).sourceType || dataSource.type);
    const normalized = sourceType.toLowerCase() === 'database' ? 'sql' : sourceType.toLowerCase();
    const bindings =
        normalized === 'card'
            ? (dataSource.cardConfig?.parameterBindings ?? [])
            : normalized === 'sql'
                ? ((dataSource.sqlConfig?.parameterBindings ?? dataSource.databaseConfig?.parameterBindings) ?? [])
                : normalized === 'metric'
                    ? (dataSource.metricConfig?.parameterBindings ?? [])
                : [];
    const values           = [];
    for (const item of bindings) {
        const key = trim(item.variableKey);
        if (key) values.push(key);
    }
    return Array.from(new Set(values));
}

function emitVariables(component                 )           {
    const directFilterEmit           = [];
    if (component.type === 'filter-input' || component.type === 'filter-select') {
        const key = trim(component.config?.variableKey);
        if (key) directFilterEmit.push(key);
    } else if (component.type === 'filter-date-range') {
        const startKey = trim(component.config?.startKey);
        const endKey = trim(component.config?.endKey);
        if (startKey) directFilterEmit.push(startKey);
        if (endKey) directFilterEmit.push(endKey);
    }

    if (!component.interaction?.enabled) return Array.from(new Set(directFilterEmit));
    const mappings = component.interaction.mappings ?? [];
    const values           = [];
    for (const mapping of mappings) {
        const key = trim(mapping.variableKey);
        if (key) values.push(key);
    }
    return Array.from(new Set([...directFilterEmit, ...values]));
}

function nodeLabel(node        , componentNames                     )         {
    if (node.startsWith('c:')) {
        const id = node.slice(2);
        return `组件(${componentNames.get(id) ?? id})`;
    }
    if (node.startsWith('v:')) {
        return `变量(${node.slice(2)})`;
    }
    return node;
}

function cycleKey(cycle          )         {
    return cycle.join('->');
}

function detectInteractionCycles(config              )           {
    const components = config.components ?? [];
    const adjacency = new Map                     ();
    const componentNames = new Map                ();

    const addEdge = (from        , to        ) => {
        if (!adjacency.has(from)) adjacency.set(from, new Set());
        adjacency.get(from)?.add(to);
    };

    for (const component of components) {
        componentNames.set(component.id, component.name || component.id);

        const emit = emitVariables(component);
        const consume = consumeVariables(component);
        const cNode = `c:${component.id}`;

        for (const v of emit) addEdge(cNode, `v:${v}`);
        for (const v of consume) addEdge(`v:${v}`, cNode);
    }

    const state = new Map                   ();
    const stack           = [];
    const seenCycles = new Set        ();
    const cycles           = [];

    const dfs = (node        ) => {
        state.set(node, 1);
        stack.push(node);

        for (const next of adjacency.get(node) ?? []) {
            const nextState = state.get(next) ?? 0;
            if (nextState === 0) {
                dfs(next);
                continue;
            }
            if (nextState === 1) {
                const idx = stack.indexOf(next);
                if (idx >= 0) {
                    const cycleNodes = [...stack.slice(idx), next];
                    const key = cycleKey(cycleNodes);
                    if (!seenCycles.has(key)) {
                        seenCycles.add(key);
                        cycles.push(cycleNodes.map((n) => nodeLabel(n, componentNames)).join(' -> '));
                    }
                }
            }
        }

        stack.pop();
        state.set(node, 2);
    };

    const allNodes = new Set        ();
    for (const [from, tos] of adjacency.entries()) {
        allNodes.add(from);
        for (const to of tos) allNodes.add(to);
    }

    for (const node of allNodes) {
        if ((state.get(node) ?? 0) === 0) dfs(node);
        if (cycles.length >= 10) break;
    }

    return cycles;
}

return {detectInteractionCycles};}());
var behavior=(function(){const DRILL_TARGET_DATA_SOURCE_TYPES = new Set(["api", "card", "sql", "dataset", "metric", "database"]);
const INTERACTION_TRANSFORMS = new Set(["raw", "string", "number", "lowercase", "uppercase"]);
const COMPONENT_ACTION_TYPES = new Set([
	"set-variable",
	"drill-down",
	"drill-up",
	"drill-view",
	"jump-url",
	"open-panel",
	"emit-intent",
]);
const JUMP_OPEN_MODES = new Set(["self", "new-tab"]);

function asTrimmedString(value         )                     {
	if (typeof value !== "string") return undefined;
	const output = value.trim();
	return output.length > 0 ? output : undefined;
}

function isPositiveNumber(value         )          {
	const numberValue = Number(value);
	return Number.isFinite(numberValue) && numberValue > 0;
}

function validateInteractionMappings(input         , path        , errors          ) {
	if (!Array.isArray(input)) {
		errors.push(`${path} 必须是数组`);
		return;
	}
	const seenVariableKeys = new Set        ();
	input.forEach((mapping, mappingIndex) => {
		const mappingPath = `${path}[${mappingIndex}]`;
		if (!mapping || typeof mapping !== "object") {
			errors.push(`${mappingPath} 必须是对象`);
			return;
		}
		const mappingRow = mapping                           ;
		const variableKey = asTrimmedString(mappingRow.variableKey);
		const sourcePath = asTrimmedString(mappingRow.sourcePath);
		if (!variableKey) {
			errors.push(`${mappingPath}.variableKey 不能为空`);
		} else if (seenVariableKeys.has(variableKey)) {
			errors.push(`${mappingPath}.variableKey 重复: ${variableKey}`);
		} else {
			seenVariableKeys.add(variableKey);
		}
		if (!sourcePath) {
			errors.push(`${mappingPath}.sourcePath 不能为空`);
		}
		const transform = String(mappingRow.transform ?? "raw")
			.trim()
			.toLowerCase();
		if (!INTERACTION_TRANSFORMS.has(transform)) {
			errors.push(`${mappingPath}.transform 非法: ${transform}`);
		}
	});
}

function validateComponentBehavior(component                         , path        , errors          ) {
	const interaction = component.interaction;
	if (interaction !== undefined && interaction !== null) {
		if (typeof interaction !== "object") {
			errors.push(`${path}.interaction 必须是对象`);
		} else {
			const mappings = (interaction                           ).mappings;
			if (mappings !== undefined && mappings !== null) {
				validateInteractionMappings(mappings, `${path}.interaction.mappings`, errors);
			}
		}
	}

	const drillDown = component.drillDown;
	let hasExecutableDrillChain = false;
	if (drillDown !== undefined && drillDown !== null) {
		if (typeof drillDown !== "object" || Array.isArray(drillDown)) {
			errors.push(`${path}.drillDown 必须是对象`);
		} else {
			hasExecutableDrillChain = validateDrillDown(drillDown                           , path, errors);
		}
	}

	validateActions(component.actions, path, errors, hasExecutableDrillChain);
}

function validateDrillTargetDataSource(input         , path        , errors          )          {
	const errorCount = errors.length;
	if (!input || typeof input !== "object" || Array.isArray(input)) {
		errors.push(`${path} 必须是对象`);
		return false;
	}
	const dataSource = input                           ;
	const sourceType = String(dataSource.sourceType ?? dataSource.type ?? "")
		.trim()
		.toLowerCase();
	if (!DRILL_TARGET_DATA_SOURCE_TYPES.has(sourceType)) {
		errors.push(`${path}.sourceType 非法: ${sourceType}`);
		return false;
	}

	if (sourceType === "sql" || sourceType === "database") {
		const config =
			dataSource.sqlConfig && typeof dataSource.sqlConfig === "object"
				? (dataSource.sqlConfig                           )
				: dataSource.databaseConfig && typeof dataSource.databaseConfig === "object"
					? (dataSource.databaseConfig                           )
					: undefined;
		if (!config) {
			errors.push(`${path} 必须配置 sqlConfig/databaseConfig`);
		} else {
			const databaseId = Number(config.databaseId ?? config.connectionId);
			if (!Number.isFinite(databaseId) || databaseId <= 0) errors.push(`${path}.databaseId 必须为正整数`);
			if (!asTrimmedString(config.query)) errors.push(`${path}.query 不能为空`);
		}
	}
	if (sourceType === "card") {
		const config = dataSource.cardConfig                                       ;
		if (!config || !isPositiveNumber(config.cardId)) errors.push(`${path}.cardConfig.cardId 必须为正整数`);
	}
	if (sourceType === "metric") {
		const config = dataSource.metricConfig                                       ;
		if (!config || !isPositiveNumber(config.cardId)) errors.push(`${path}.metricConfig.cardId 必须为正整数`);
	}
	if (sourceType === "api") {
		const config = dataSource.apiConfig                                       ;
		if (!config || !asTrimmedString(config.url)) errors.push(`${path}.apiConfig.url 不能为空`);
	}
	if (sourceType === "dataset") {
		const config = dataSource.datasetConfig                                       ;
		const queryBody = config?.queryBody                                       ;
		if (!queryBody || typeof queryBody !== "object" || Array.isArray(queryBody)) {
			errors.push(`${path}.datasetConfig.queryBody 必须是对象`);
		} else {
			if (!isPositiveNumber(queryBody.database)) errors.push(`${path}.datasetConfig.queryBody.database 必须为正整数`);
			const queryType = String(queryBody.type ?? "query")
				.trim()
				.toLowerCase();
			if (queryType === "native") {
				const nativeQuery = queryBody.native                                       ;
				if (!nativeQuery || !asTrimmedString(nativeQuery.query)) {
					errors.push(`${path}.datasetConfig.queryBody.native.query 不能为空`);
				}
			} else if (!queryBody.query || typeof queryBody.query !== "object" || Array.isArray(queryBody.query)) {
				errors.push(`${path}.datasetConfig.queryBody.query 必须是对象`);
			}
		}
	}
	return errors.length === errorCount;
}

function validateDrillDown(drillDown                         , path        , errors          )          {
	if (drillDown.enabled !== undefined && typeof drillDown.enabled !== "boolean") {
		errors.push(`${path}.drillDown.enabled 必须是布尔值`);
	}
	const levels = drillDown.levels;
	if (!Array.isArray(levels)) {
		errors.push(`${path}.drillDown.levels 必须是数组`);
		return false;
	}
	let hasExecutableLevel = false;
	levels.forEach((level, levelIndex) => {
		const levelErrorCount = errors.length;
		const levelPath = `${path}.drillDown.levels[${levelIndex}]`;
		if (!level || typeof level !== "object" || Array.isArray(level)) {
			errors.push(`${levelPath} 必须是对象`);
			return;
		}
		const levelRow = level                           ;
		if (!asTrimmedString(levelRow.label)) {
			errors.push(`${levelPath}.label 不能为空`);
		}
		if (levelRow.inheritContext !== undefined && typeof levelRow.inheritContext !== "boolean") {
			errors.push(`${levelPath}.inheritContext 必须是布尔值`);
		}

		const cardId = Number(levelRow.cardId);
		const isLegacy = Number.isFinite(cardId) && cardId > 0 && Boolean(asTrimmedString(levelRow.paramName));
		const levelDataSource = levelRow.dataSource;
		const levelDataSourceRow =
			levelDataSource && typeof levelDataSource === "object" && !Array.isArray(levelDataSource)
				? (levelDataSource                           )
				: undefined;
		const sourceType = String(levelDataSourceRow?.sourceType ?? levelDataSourceRow?.type ?? "")
			.trim()
			.toLowerCase();
		const hasGenericTarget = DRILL_TARGET_DATA_SOURCE_TYPES.has(sourceType);
		const hasGenericMappings = Array.isArray(levelRow.mappings) && levelRow.mappings.length > 0;
		if (!isLegacy && !(hasGenericTarget && hasGenericMappings)) {
			errors.push(`${levelPath} 必须配置下一层数据源和字段映射，或提供旧版 cardId + paramName`);
		}
		if (levelDataSourceRow) {
			validateDrillTargetDataSource(levelDataSourceRow, `${levelPath}.dataSource`, errors);
		}
		if (levelRow.mappings !== undefined && levelRow.mappings !== null) {
			validateInteractionMappings(levelRow.mappings, `${levelPath}.mappings`, errors);
		}
		if ((isLegacy || (hasGenericTarget && hasGenericMappings)) && errors.length === levelErrorCount) {
			hasExecutableLevel = true;
		}
	});
	return drillDown.enabled === true && hasExecutableLevel;
}

function validateActions(input         , path        , errors          , hasExecutableDrillChain         ) {
	if (input === undefined || input === null) return;
	if (!Array.isArray(input)) {
		errors.push(`${path}.actions 必须是数组`);
		return;
	}
	input.forEach((action, actionIndex) => {
		const actionPath = `${path}.actions[${actionIndex}]`;
		if (!action || typeof action !== "object") {
			errors.push(`${actionPath} 必须是对象`);
			return;
		}
		const actionRow = action                           ;
		const actionType = asTrimmedString(actionRow.type);
		if (!actionType || !COMPONENT_ACTION_TYPES.has(actionType)) {
			errors.push(`${actionPath}.type 非法: ${String(actionRow.type ?? "")}`);
		}
		if ((actionType === "drill-down" || actionType === "drill-up") && !hasExecutableDrillChain) {
			errors.push(`${actionPath} 必须关联启用有效下钻链路`);
		}
		const mappings = actionRow.mappings;
		if (mappings !== undefined && mappings !== null) {
			validateInteractionMappings(mappings, `${actionPath}.mappings`, errors);
		}
		if (actionType === "jump-url") {
			if (!asTrimmedString(actionRow.jumpUrlTemplate)) {
				errors.push(`${actionPath}.jumpUrlTemplate 不能为空`);
			}
			const openMode = String(actionRow.jumpOpenMode ?? "new-tab")
				.trim()
				.toLowerCase();
			if (!JUMP_OPEN_MODES.has(openMode)) {
				errors.push(`${actionPath}.jumpOpenMode 非法: ${openMode}`);
			}
		}
		if (actionType === "open-panel" && !asTrimmedString(actionRow.panelTitle)) {
			errors.push(`${actionPath}.panelTitle 不能为空`);
		}
		if (actionType === "drill-view" && !asTrimmedString(actionRow.drillViewId)) {
			errors.push(`${actionPath}.drillViewId 不能为空`);
		}
		if (actionType === "emit-intent" && !asTrimmedString(actionRow.intentName)) {
			errors.push(`${actionPath}.intentName 不能为空`);
		}
	});
}

return {validateComponentBehavior,validateDrillTargetDataSource};}());
var spec=(function(){var validateComponentBehavior=behavior.validateComponentBehavior;
             
	               
	                
	             
	                  
	                     
	           
	            
                 
                                                      

const SCREEN_SCHEMA_VERSION = 1;

const COMPONENT_TYPES = new Set                         ([
	"line-chart",
	"bar-chart",
	"pie-chart",
	"gauge-chart",
	"scatter-chart",
	"radar-chart",
	"funnel-chart",
	"map-chart",
	"combo-chart",
	"wordcloud-chart",
	"treemap-chart",
	"sunburst-chart",
	"waterfall-chart",
	"gantt-chart",
	"sankey-chart",
	"heatmap-chart",
	"graph-chart",
	"candlestick-chart",
	"boxplot-chart",
	"parallel-chart",
	"calendar-chart",
	"tree-chart",
	"themeRiver-chart",
	"pictorialBar-chart",
	"border-box",
	"decoration",
	"scroll-board",
	"scroll-ranking",
	"water-level",
	"digital-flop",
	"flyline-chart",
	"percent-pond",
	"title",
	"markdown-text",
	"number-card",
	"stat-card",
	"progress-bar",
	"tab-switcher",
	"carousel",
	"countdown",
	"marquee",
	"shape",
	"container",
	"section-panel",
	"divider",
	"datetime",
	"image",
	"video",
	"iframe",
	"table",
	"filter-input",
	"filter-select",
	"filter-date-range",
	"richtext",
	"globe-chart",
	"bar3d-chart",
	"scatter3d-chart",
	// P2/P3 扩展图表
	"effectScatter-chart",
	"lines-chart",
	"bar-racing-chart",
	"polar-line-chart",
	"polar-bar-chart",
	"liquidFill-chart",
	"bar3D-chart",
	"scatter3D-chart",
	"line3D-chart",
	"surface-chart",
	"map3D-chart",
]);

const THEMES = new Set             ([
	"legacy-dark",
	"titanium",
	"glacier",
	"light-business",
	"dark-command",
	"enterprise-light",
	"enterprise-dark",
	"brand-custom",
]);
const DATA_SOURCE_TYPES = new Set(["static", "api", "card", "sql", "dataset", "metric", "database"]);
const VARIABLE_TYPES = new Set(["string", "number", "date"]);
const VARIABLE_KEY_PATTERN = /^[A-Za-z_][A-Za-z0-9_:\.-]{0,63}$/;
const VISIBILITY_MATCH_MODES = new Set([
	"equals",
	"not-equals",
	"not-in",
	"contains",
	"not-contains",
	"starts-with",
	"ends-with",
	"empty",
	"not-empty",
]);

function asNumber(value         , fallback        , min         )         {
	const n = Number(value);
	if (!Number.isFinite(n)) return fallback;
	if (typeof min === "number" && n < min) return fallback;
	return n;
}

function asString(value         )                     {
	return typeof value === "string" ? value : undefined;
}

function asTrimmedString(value         )                     {
	if (typeof value !== "string") return undefined;
	const out = value.trim();
	return out.length > 0 ? out : undefined;
}

function validateVisibilityRuleConfig(config                                     , path        , errors          ) {
	if (!config || typeof config !== "object") {
		return;
	}
	if (config.visibilityRuleEnabled !== true) {
		return;
	}
	const variableKey = asTrimmedString(config.visibilityVariableKey);
	if (!variableKey) {
		errors.push(`${path}.config.visibilityVariableKey 不能为空`);
	}
	const mode = String(config.visibilityMatchMode ?? "equals")
		.trim()
		.toLowerCase();
	if (!VISIBILITY_MATCH_MODES.has(mode)) {
		errors.push(`${path}.config.visibilityMatchMode 非法: ${mode}`);
		return;
	}
	if (mode === "empty" || mode === "not-empty") {
		return;
	}
	const values = config.visibilityMatchValues;
	if (values === undefined || values === null) {
		return;
	}
	if (Array.isArray(values) && values.length > 200) {
		errors.push(`${path}.config.visibilityMatchValues 数量不能超过 200`);
	}
}

function normalizeGlobalVariables(input         )                         {
	if (!Array.isArray(input)) return [];
	return input.reduce                        ((acc, item) => {
		if (!item || typeof item !== "object") return acc;
		const row = item                           ;
		const key = asTrimmedString(row.key);
		if (!key) return acc;
		const dependsOn = asTrimmedString(row.dependsOn);
		acc.push({
			key,
			label: asString(row.label) || key,
			type: row.type === "number" || row.type === "date" ? row.type : "string",
			defaultValue: asString(row.defaultValue),
			description: asString(row.description),
			...(dependsOn ? { dependsOn } : {}),
		});
		return acc;
	}, []);
}

function normalizeComponent(input         , index        , warnings          )                         {
	if (!input || typeof input !== "object") {
		warnings.push(`components[${index}] is not an object`);
		return null;
	}

	const row = input                           ;
	const rawType = asString(row.type);
	const type =
		rawType && COMPONENT_TYPES.has(rawType                           ) ? (rawType                           ) : null;
	if (!type) {
		warnings.push(`components[${index}].type is invalid: ${String(rawType)}`);
		return null;
	}

	const id = asTrimmedString(row.id) || `comp_autogen_${Date.now()}_${index}`;
	const baseConfig = row.config && typeof row.config === "object" ? (row.config                           ) : {};
	const config = normalizeComponentConfig(id, type, baseConfig);
	const dataSource = normalizeDataSource(row.dataSource);

	return {
		id,
		groupId: asTrimmedString(row.groupId),
		parentContainerId: asTrimmedString(row.parentContainerId),
		type,
		name: asString(row.name) || `${type}-${index + 1}`,
		x: asNumber(row.x, 0),
		y: asNumber(row.y, 0),
		width: asNumber(row.width, 240, 20),
		height: asNumber(row.height, 120, 20),
		zIndex: asNumber(row.zIndex, index),
		locked: Boolean(row.locked),
		visible: row.visible === undefined ? true : Boolean(row.visible),
		config,
		dataSource,
		drillDown: row.drillDown                                ,
		actions: row.actions                              ,
		interaction: row.interaction                                  ,
	};
}

function shouldFillConfigValue(value         )          {
	if (value === undefined || value === null) return true;
	if (typeof value === "string") return value.trim().length === 0;
	if (Array.isArray(value)) return value.length === 0;
	return false;
}

function readStringConfigValue(value         )                     {
	if (typeof value !== "string") return undefined;
	const trimmed = value.trim();
	return trimmed.length > 0 ? trimmed : undefined;
}

function copyConfigValueIfEmpty(config                         , targetKey        , sourceValue         ) {
	if (!shouldFillConfigValue(config[targetKey])) return;
	if (sourceValue === undefined || sourceValue === null) return;
	if (typeof sourceValue === "string" && sourceValue.trim().length === 0) return;
	config[targetKey] = sourceValue;
}

function readColorArray(value         )           {
	if (!Array.isArray(value)) return [];
	const colors           = [];
	for (const item of value) {
		if (typeof item !== "string") continue;
		const color = item.trim();
		if (color.length > 0) {
			colors.push(color);
		}
	}
	return colors;
}

function normalizeLegacyAxisSeries(series         )          {
	if (!Array.isArray(series)) return series;
	return series.map((item) => {
		if (!item || typeof item !== "object" || Array.isArray(item)) {
			return item;
		}
		const row = item                           ;
		const dataKey = readStringConfigValue(row.dataKey);
		if (!dataKey || !shouldFillConfigValue(row.field)) {
			return item;
		}
		return {
			...row,
			field: dataKey,
		};
	});
}

function migrateLegacyGeneratedComponentConfig(
	type                         ,
	config                         ,
)                          {
	const migrated = { ...config };

	if (type === "filter-date-range") {
		copyConfigValueIfEmpty(migrated, "startKey", migrated.startVariableKey);
		copyConfigValueIfEmpty(migrated, "endKey", migrated.endVariableKey);
		copyConfigValueIfEmpty(migrated, "startVariableKey", migrated.startKey);
		copyConfigValueIfEmpty(migrated, "endVariableKey", migrated.endKey);
	}

	if (type === "line-chart" || type === "bar-chart" || type === "combo-chart") {
		copyConfigValueIfEmpty(migrated, "xAxisField", migrated.categoryKey);
		migrated.series = normalizeLegacyAxisSeries(migrated.series);

		if (shouldFillConfigValue(migrated.seriesColors)) {
			const explicitColors = readColorArray(migrated.colors);
			if (explicitColors.length > 0) {
				migrated.seriesColors = explicitColors;
			} else if (Array.isArray(migrated.series)) {
				const legacySeriesColors = migrated.series.map((item) =>
					item && typeof item === "object" && !Array.isArray(item)
						? (item                           ).color
						: undefined,
				);
				const seriesColors = readColorArray(legacySeriesColors);
				if (seriesColors.length > 0) {
					migrated.seriesColors = seriesColors;
				}
			}
		}
	}

	if (type === "bar-chart") {
		const orientation = readStringConfigValue(migrated.orientation)?.toLowerCase();
		if (shouldFillConfigValue(migrated.horizontal) && orientation) {
			migrated.horizontal = orientation === "horizontal";
		}
		const legacyStack = readStringConfigValue(migrated.stack)?.toLowerCase();
		if (shouldFillConfigValue(migrated.stackMode) && legacyStack && legacyStack !== "off" && legacyStack !== "none") {
			migrated.stackMode = "stack";
		}
	}

	if (type === "line-chart" && shouldFillConfigValue(migrated.smooth) && migrated.lineSmooth !== undefined) {
		migrated.smooth = migrated.lineSmooth !== false;
	}

	if (type === "table") {
		copyConfigValueIfEmpty(migrated, "bodyBackground", migrated.backgroundColor);
		copyConfigValueIfEmpty(migrated, "oddRowBackground", migrated.backgroundColor);
		copyConfigValueIfEmpty(migrated, "evenRowBackground", migrated.stripeColor);
	}

	if (type === "number-card") {
		copyConfigValueIfEmpty(migrated, "suffix", migrated.unit);
		copyConfigValueIfEmpty(migrated, "valueFontSize", migrated.fontSize);
		copyConfigValueIfEmpty(migrated, "componentBorderRadius", migrated.borderRadius);
	}

	return migrated;
}

function normalizeComponentConfig(
	id        ,
	type                         ,
	config                         ,
)                          {
	const migratedConfig = migrateLegacyGeneratedComponentConfig(type, config);
	if (type === "gantt-chart" && id === "pmcc-execution-gantt") {
		return {
			...migratedConfig,
			renderMode: asTrimmedString(migratedConfig.renderMode) || "board",
			nameField: asTrimmedString(migratedConfig.nameField) || "name",
			startField: asTrimmedString(migratedConfig.startField) || "planDate",
			endField: asTrimmedString(migratedConfig.endField) || "actualDate",
			categoryField: asTrimmedString(migratedConfig.categoryField) || "majorProjectName",
			statusField: asTrimmedString(migratedConfig.statusField) || "riskLevel",
		};
	}
	return migratedConfig;
}

function normalizeDataSource(input         )                                {
	if (!input || typeof input !== "object") {
		return undefined;
	}
	const dataSource = { ...(input                           ) };
	const sourceTypeRaw = asTrimmedString(dataSource.sourceType);
	const typeRaw = asTrimmedString(dataSource.type);
	const normalized = sourceTypeRaw ?? typeRaw;
	if (!normalized) {
		return dataSource                                            ;
	}
	const canonical = normalized.toLowerCase() === "database" ? "sql" : normalized;
	dataSource.sourceType = canonical;
	dataSource.type = canonical;

	// Legacy compatibility: migrate databaseConfig => sqlConfig when needed.
	if (canonical === "sql" && !dataSource.sqlConfig && dataSource.databaseConfig) {
		dataSource.sqlConfig = dataSource.databaseConfig;
	}
	return dataSource                                            ;
}

function normalizeCarouselConfig(input         )                             {
	if (!input || typeof input !== "object") {
		return undefined;
	}
	const row = input                           ;
	const transition = asTrimmedString(row.transition);
	return {
		enabled: row.enabled === undefined ? false : Boolean(row.enabled),
		intervalSeconds: asNumber(row.intervalSeconds, 30, 1),
		transition: transition === "slide-left" || transition === "slide-up" || transition === "none" ? transition : "fade",
		transitionDuration: asNumber(row.transitionDuration, 800, 0),
		loop: row.loop === undefined ? true : Boolean(row.loop),
	};
}

function normalizePages(input         , warnings          )                           {
	if (input === undefined) {
		return undefined;
	}
	if (!Array.isArray(input)) {
		warnings.push("pages is not an array, fallback to []");
		return [];
	}
	return input.reduce              ((acc, item, pageIndex) => {
		if (!item || typeof item !== "object") {
			warnings.push(`pages[${pageIndex}] is not an object`);
			return acc;
		}
		const row = item                           ;
		const rawComponents = Array.isArray(row.components) ? row.components : [];
		if (!Array.isArray(row.components) && row.components !== undefined) {
			warnings.push(`pages[${pageIndex}].components is not an array, fallback to []`);
		}
		acc.push({
			id: asTrimmedString(row.id) || `page_${pageIndex + 1}`,
			name: asString(row.name) || `页面 ${pageIndex + 1}`,
			components: rawComponents
				.map((component, componentIndex) => normalizeComponent(component, componentIndex, warnings))
				.filter((component)                               => component !== null),
			backgroundColor: asString(row.backgroundColor),
			backgroundImage: asTrimmedString(row.backgroundImage),
		});
		return acc;
	}, []);
}

function normalizeCustomTheme(input         )                                {
	if (!input || typeof input !== "object" || Array.isArray(input)) {
		return undefined;
	}
	const out                    = {};
	for (const key of [
		"primaryColor",
		"backgroundColor",
		"textPrimary",
		"textSecondary",
		"borderColor",
		"cardBackground",
		"fontFamily",
	]         ) {
		const value = asTrimmedString((input                           )[key]);
		if (value) {
			out[key] = value;
		}
	}
	return Object.keys(out).length > 0 ? out : undefined;
}

function normalizeScreenConfig(
	input         ,
	options                           ,
)                                               {
	const warnings           = [];
	const row = input && typeof input === "object" ? (input                           ) : {};

	const schemaVersion = asNumber(row.schemaVersion, SCREEN_SCHEMA_VERSION, 1);
	if (schemaVersion < SCREEN_SCHEMA_VERSION) {
		warnings.push(`schemaVersion upgraded from ${schemaVersion} to ${SCREEN_SCHEMA_VERSION}`);
	}

	const id = options?.id ?? row.id ?? "";
	const width = asNumber(row.width, 1920, 200);
	const height = asNumber(row.height, 1080, 120);
	const backgroundColor = asString(row.backgroundColor) || "#1e1f26";
	const themeRaw = asString(row.theme);
	const theme = themeRaw && THEMES.has(themeRaw               ) ? (themeRaw               ) : undefined;
	const classificationRaw = asTrimmedString(row.classification)?.toUpperCase();
	const classification =
		classificationRaw &&
		(classificationRaw === "PUBLIC" ||
			classificationRaw === "INTERNAL" ||
			classificationRaw === "SECRET" ||
			classificationRaw === "CONFIDENTIAL")
			? classificationRaw
			: undefined;
	const domainId = asTrimmedString(row.domainId);

	const rawComponents = Array.isArray(row.components) ? row.components : [];
	const components = rawComponents
		.map((item, idx) => normalizeComponent(item, idx, warnings))
		.filter((item)                          => item !== null);

	if (!Array.isArray(row.components) && row.components !== undefined) {
		warnings.push("components is not an array, fallback to []");
	}

	const config               = {
		schemaVersion: SCREEN_SCHEMA_VERSION,
		id: String(id),
		name: asString(row.name) || "未命名大屏",
		description: asString(row.description) || "",
		updatedAt: asString(row.updatedAt),
		width,
		height,
		backgroundColor,
		backgroundImage: asTrimmedString(row.backgroundImage),
		fontFamily: asTrimmedString(row.fontFamily),
		theme,
		customTheme: normalizeCustomTheme(row.customTheme),
		classification,
		domainId,
		components,
		globalVariables: normalizeGlobalVariables(row.globalVariables),
		pages: normalizePages(row.pages, warnings),
		carouselConfig: normalizeCarouselConfig(row.carouselConfig),
	};

	return { config, warnings };
}

function buildScreenPayload(config              )                     {
	// Sprint-24 F3：创建大屏强制必填密级。如果 config.classification 已经
	// 提供（来自模板 intake / 编辑器），原样透传给后端；否则后端会 400 引导
	// 用户回到属性面板补登。
	const classificationRaw = (config                                      ).classification;
	const classificationUpper =
		typeof classificationRaw === "string" && classificationRaw.trim()
			? (classificationRaw.trim().toUpperCase()                                                     )
			: undefined;
	const validClassifications = new Set(["PUBLIC", "INTERNAL", "SECRET", "CONFIDENTIAL"]);
	const classification =
		classificationUpper && validClassifications.has(classificationUpper) ? classificationUpper : undefined;
	const domainId = (config                                ).domainId?.trim();
	return {
		schemaVersion: SCREEN_SCHEMA_VERSION,
		name: config.name,
		description: config.description,
		width: config.width,
		height: config.height,
		backgroundColor: config.backgroundColor,
		backgroundImage: config.backgroundImage,
		fontFamily: config.fontFamily,
		theme: config.theme,
		customTheme: config.customTheme,
		components: config.components,
		globalVariables: config.globalVariables ?? [],
		pages: config.pages ?? [],
		carouselConfig: config.carouselConfig,
		...(classification ? { classification } : {}),
		...(domainId ? { domainId } : {}),
	};
}

function sortJsonValue(value         )          {
	if (Array.isArray(value)) return value.map(sortJsonValue);
	if (!value || typeof value !== "object") return value;
	const row = value                           ;
	return Object.keys(row)
		.sort()
		.reduce                         ((output, key) => {
			output[key] = sortJsonValue(row[key]);
			return output;
		}, {});
}

function isSameMirroredComponent(left         , right         ) {
	if (left === right) return true;
	try {
		return JSON.stringify(sortJsonValue(left)) === JSON.stringify(sortJsonValue(right));
	} catch {
		return false;
	}
}

function validateScreenPayload(input         )                                           {
	const errors           = [];
	const warnings           = [];
	if (!input || typeof input !== "object") {
		return { errors: ["payload must be object"], warnings };
	}
	const row = input                           ;

	const schemaVersionRaw = row.schemaVersion;
	if (schemaVersionRaw !== undefined && schemaVersionRaw !== null) {
		const schemaVersion = Number(schemaVersionRaw);
		if (!Number.isInteger(schemaVersion)) {
			errors.push("schemaVersion 必须是整数");
		} else if (schemaVersion > SCREEN_SCHEMA_VERSION) {
			errors.push(`schemaVersion=${schemaVersion} 高于当前支持版本 v${SCREEN_SCHEMA_VERSION}`);
		} else if (schemaVersion < SCREEN_SCHEMA_VERSION) {
			warnings.push(`schemaVersion=${schemaVersion} 将按 v${SCREEN_SCHEMA_VERSION} 处理`);
		}
	} else {
		warnings.push(`schemaVersion 缺失，将按 v${SCREEN_SCHEMA_VERSION} 处理`);
	}

	const width = Number(row.width);
	if (!Number.isFinite(width) || width < 200 || width > 7680) {
		errors.push("width 超出范围 [200,7680]");
	}
	const height = Number(row.height);
	if (!Number.isFinite(height) || height < 120 || height > 4320) {
		errors.push("height 超出范围 [120,4320]");
	}

	const rawComponents = row.components;
	const componentEntries                                         = [];
	const rootComponentsById = new Map                 ();
	if (!Array.isArray(rawComponents)) {
		errors.push("components 必须是数组");
	} else {
		rawComponents.forEach((item, idx) => {
			componentEntries.push({ item, path: `components[${idx}]` });
			if (item && typeof item === "object" && !Array.isArray(item)) {
				const id = asTrimmedString((item                           ).id);
				if (id) rootComponentsById.set(id, item);
			}
		});
	}
	const rawPages = row.pages;
	if (rawPages !== undefined && rawPages !== null) {
		if (!Array.isArray(rawPages)) {
			errors.push("pages 必须是数组");
		} else {
			rawPages.forEach((page, pageIdx) => {
				const pagePath = `pages[${pageIdx}]`;
				if (!page || typeof page !== "object" || Array.isArray(page)) {
					errors.push(`${pagePath} 必须是对象`);
					return;
				}
				const pageComponents = (page                           ).components;
				if (!Array.isArray(pageComponents)) {
					errors.push(`${pagePath}.components 必须是数组`);
					return;
				}
				pageComponents.forEach((item, componentIdx) => {
					if (item && typeof item === "object" && !Array.isArray(item)) {
						const id = asTrimmedString((item                           ).id);
						if (id && isSameMirroredComponent(rootComponentsById.get(id), item)) return;
					}
					componentEntries.push({ item, path: `${pagePath}.components[${componentIdx}]` });
				});
			});
		}
	}

	componentEntries.forEach(({ item, path }) => {
			if (!item || typeof item !== "object") {
				errors.push(`${path} 必须是对象`);
				return;
			}
			const component = item                           ;
			const id = typeof component.id === "string" ? component.id.trim() : "";
			if (!id) {
				errors.push(`${path}.id 不能为空`);
			}
			const type = typeof component.type === "string" ? component.type.trim() : "";
			const hasPlugin = Boolean(
				component.config &&
					typeof component.config === "object" &&
					(component.config                           ).__plugin &&
					typeof (component.config                           ).__plugin === "object",
			);
			if (!type) {
				errors.push(`${path}.type 不能为空`);
			} else if (!COMPONENT_TYPES.has(type                           ) && !hasPlugin) {
				errors.push(`${path}.type 不支持: ${type}`);
			} else if (!COMPONENT_TYPES.has(type                           ) && hasPlugin) {
				warnings.push(`${path}.type=${type} 通过插件模式放行`);
			}
			const cWidth = Number(component.width);
			const cHeight = Number(component.height);
			if (!Number.isFinite(cWidth) || cWidth <= 0) {
				errors.push(`${path}.width 必须大于0`);
			}
			if (!Number.isFinite(cHeight) || cHeight <= 0) {
				errors.push(`${path}.height 必须大于0`);
			}
			const dataSource = component.dataSource                                       ;
			if (dataSource && typeof dataSource === "object") {
				const sourceType = String(dataSource.sourceType ?? dataSource.type ?? "")
					.trim()
					.toLowerCase();
				if (sourceType && !DATA_SOURCE_TYPES.has(sourceType)) {
					errors.push(`${path}.dataSource.sourceType 非法: ${sourceType}`);
				}
			}
			const config =
				component.config && typeof component.config === "object"
					? (component.config                           )
					: undefined;
			validateVisibilityRuleConfig(config, path, errors);
			validateComponentBehavior(component, path, errors);
	});

	const rawVariables = row.globalVariables;
	if (rawVariables !== undefined && rawVariables !== null) {
		if (!Array.isArray(rawVariables)) {
			errors.push("globalVariables 必须是数组");
		} else {
			const keySet = new Set        ();
			rawVariables.forEach((item, idx) => {
				const path = `globalVariables[${idx}]`;
				if (!item || typeof item !== "object") {
					errors.push(`${path} 必须是对象`);
					return;
				}
				const variable = item                           ;
				const key = typeof variable.key === "string" ? variable.key.trim() : "";
				if (!key) {
					errors.push(`${path}.key 不能为空`);
				} else {
					if (!VARIABLE_KEY_PATTERN.test(key)) {
						errors.push(`${path}.key 格式非法: ${key}`);
					}
					if (keySet.has(key)) {
						errors.push(`${path}.key 重复: ${key}`);
					}
					keySet.add(key);
				}
				if (variable.type !== undefined && variable.type !== null) {
					const varType = String(variable.type);
					if (!VARIABLE_TYPES.has(varType)) {
						errors.push(`${path}.type 非法: ${varType}`);
					}
				}
			});
		}
	}

	return { errors, warnings };
}

return {SCREEN_SCHEMA_VERSION,VARIABLE_KEY_PATTERN,normalizeGlobalVariables,normalizeComponent,normalizeScreenConfig,buildScreenPayload,validateScreenPayload};}());
var issues=(function(){var detectInteractionCycles=graph.detectInteractionCycles,buildScreenPayload=spec.buildScreenPayload,validateScreenPayload=spec.validateScreenPayload;


function sourceType(dataSource                   )         {
	const raw = String(dataSource?.sourceType ?? dataSource?.type ?? "static")
		.trim()
		.toLowerCase();
	return raw === "database" ? "sql" : raw;
}

function componentLocations(config              )                      {
	if (config.pages?.length) {
		return config.pages.flatMap((page, pageIndex) =>
			page.components.map((component) => ({
				component,
				pageIndex,
				pageName: page.name,
			})),
		);
	}
	return (config.components ?? []).map((component) => ({ component }));
}

function issueForComponent(
	location                   ,
	code        ,
	message        ,
	category                              ,
	tab                         ,
)                       {
	const { component, pageIndex, pageName } = location;
	return {
		id: `${code}:${pageIndex ?? "root"}:${component.id}`,
		code,
		level: "blocker",
		category,
		message,
		componentId: component.id,
		componentName: component.name || component.id,
		pageIndex,
		pageName,
		tab,
	};
}

function dataSourceIssues(location                   )                         {
	const dataSource = location.component.dataSource;
	const type = sourceType(dataSource);
	if (!dataSource || type === "static") return [];

	const issues                         = [];
	const add = (code        , message        ) => {
		issues.push(issueForComponent(location, code, message, "data", "data"));
	};
	if (type === "card" && Number(dataSource.cardConfig?.cardId ?? 0) <= 0) {
		add("DATA_SOURCE_CARD_MISSING", "尚未选择可用的分析卡片");
	} else if (type === "metric" && Number(dataSource.metricConfig?.cardId ?? 0) <= 0) {
		add("DATA_SOURCE_METRIC_CARD_MISSING", "指标数据源尚未绑定查询卡片");
	} else if (type === "api") {
		if (!dataSource.apiConfig?.url?.trim()) {
			add("DATA_SOURCE_API_URL_MISSING", "接口数据源尚未填写访问地址");
		}
		if (!dataSource.classificationSubjectKey?.trim()) {
			add("DATA_SOURCE_IDENTITY_MISSING", "接口数据源尚未绑定治理资产标识");
		}
	} else if (type === "sql") {
		const sql = dataSource.sqlConfig ?? dataSource.databaseConfig;
		const databaseId = Number(sql?.databaseId ?? sql?.connectionId);
		if (!Number.isFinite(databaseId) || databaseId <= 0) {
			add("DATA_SOURCE_DATABASE_MISSING", "SQL 数据源尚未选择有效数据库；旧版导入内容请重新绑定当前环境数据库后保存");
		}
		if (!sql?.query?.trim()) {
			add("DATA_SOURCE_SQL_MISSING", "SQL 数据源尚未填写查询语句");
		}
	} else if (type === "dataset") {
		const queryBody = dataSource.datasetConfig?.queryBody;
		if (!queryBody || typeof queryBody !== "object" || Array.isArray(queryBody)) {
			add("DATA_SOURCE_DATASET_MISSING", "数据集查询配置不完整");
		}
	}
	return issues;
}

function fieldMappingIssues(location                   )                         {
	const raw = location.component.config._fieldMapping;
	if (raw === undefined) return [];
	if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
		return [issueForComponent(location, "FIELD_MAPPING_INVALID", "字段映射配置格式不正确", "data", "data")];
	}
	const mapping = raw                           ;
	const stringFields = ["dimension", "groupBy", "sizeField", "sortField"];
	const invalidStringField = stringFields.some((key) => mapping[key] !== undefined && typeof mapping[key] !== "string");
	const invalidMeasures =
		mapping.measures !== undefined &&
		(!Array.isArray(mapping.measures) || mapping.measures.some((item) => typeof item !== "string"));
	if (invalidStringField || invalidMeasures) {
		return [issueForComponent(location, "FIELD_MAPPING_INVALID", "字段映射包含无效字段", "data", "data")];
	}
	return [];
}

function locateValidationIssue(config              , message        )                                {
	const pageMatch = message.match(/^pages\[(\d+)]\.components\[(\d+)]/);
	if (pageMatch) {
		const pageIndex = Number(pageMatch[1]);
		const page = config.pages?.[pageIndex];
		const component = page?.components[Number(pageMatch[2])];
		return component ? { component, pageIndex, pageName: page?.name } : undefined;
	}
	const rootMatch = message.match(/^components\[(\d+)]/);
	const component = rootMatch ? config.components?.[Number(rootMatch[1])] : undefined;
	if (!component) return undefined;
	const pageIndex = config.pages?.findIndex((page) => page.components.some((item) => item.id === component.id));
	const resolvedPageIndex = pageIndex !== undefined && pageIndex >= 0 ? pageIndex : undefined;
	return {
		component,
		pageIndex: resolvedPageIndex,
		pageName: resolvedPageIndex === undefined ? undefined : config.pages?.[resolvedPageIndex]?.name,
	};
}

function validationCategory(message        )                                                                           {
	if (message.includes("dataSource")) return { category: "data", tab: "data" };
	if (message.includes("interaction") || message.includes("drillDown") || message.includes("actions")) {
		return { category: "interaction", tab: "interaction" };
	}
	if (message.includes("globalVariables") || message.includes("variableKey")) {
		return { category: "variable", tab: "interaction" };
	}
	return { category: "canvas", tab: "style" };
}

function readableValidationMessage(message        , location                    )         {
	const prefix = location ? `${location.component.name || location.component.id}：` : "";
	if (message.includes("variableKey 不能为空")) return `${prefix}交互映射的目标变量不能为空`;
	if (message.includes("variableKey 重复")) return `${prefix}交互映射存在重复变量`;
	if (message.includes(".width 必须大于0")) return `${prefix}组件宽度必须大于 0`;
	if (message.includes(".height 必须大于0")) return `${prefix}组件高度必须大于 0`;
	if (message.includes("globalVariables"))
		return `全局变量配置不完整：${message.replace(/^globalVariables\[\d+]\.?/, "")}`;
	return `${prefix}${message.replace(/^pages\[\d+]\.components\[\d+]\.?/, "").replace(/^components\[\d+]\.?/, "")}`;
}

function deriveScreenAuthoringIssues(config              )                         {
	const issues                         = [];
	if (!config.classification) {
		issues.push({
			id: "SCREEN_CLASSIFICATION_MISSING",
			code: "SCREEN_CLASSIFICATION_MISSING",
			level: "blocker",
			category: "canvas",
			message: "大屏尚未设置密级",
			tab: "style",
		});
	}

	for (const location of componentLocations(config)) {
		issues.push(...dataSourceIssues(location));
		issues.push(...fieldMappingIssues(location));
	}

	const validation = validateScreenPayload(buildScreenPayload(config));
	validation.errors.forEach((message, index) => {
		const location = locateValidationIssue(config, message);
		const target = validationCategory(message);
		issues.push({
			id: `SPEC_ERROR:${index}:${message}`,
			code: "SCREEN_SPEC_INVALID",
			level: "blocker",
			category: target.category,
			message: readableValidationMessage(message, location),
			componentId: location?.component.id,
			componentName: location?.component.name,
			pageIndex: location?.pageIndex,
			pageName: location?.pageName,
			tab: target.tab,
		});
	});
	validation.warnings.forEach((message, index) => {
		issues.push({
			id: `SPEC_WARNING:${index}:${message}`,
			code: "SCREEN_SPEC_WARNING",
			level: "warning",
			category: "canvas",
			message,
			tab: "style",
		});
	});

	const cycleConfigs = config.pages?.length
		? config.pages.map((page) => ({ ...config, components: page.components, pages: undefined }))
		: [config];
	cycleConfigs.forEach((pageConfig, pageIndex) => {
		detectInteractionCycles(pageConfig).forEach((message, cycleIndex) => {
			issues.push({
				id: `INTERACTION_CYCLE:${pageIndex}:${cycleIndex}`,
				code: "INTERACTION_CYCLE",
				level: "warning",
				category: "interaction",
				message: `存在循环联动：${message}`,
				pageIndex: config.pages?.length ? pageIndex : undefined,
				pageName: config.pages?.[pageIndex]?.name,
				tab: "interaction",
			});
		});
	});
	return issues;
}

return {deriveScreenAuthoringIssues};}());
return Object.assign({},graph,spec,issues);}());
window.DTS_SCREEN_SPEC_META={
  "source_files_sha256": {
    "source/dts-platform-webapp/src/analytics/pages/screens/interactionGraph.ts": "aada2bdd98701b8ad9e389e3a108542619ca254aa77ef21228a2adf6d8394d2b",
    "source/dts-platform-webapp/src/analytics/pages/screens/screenSpecBehaviorValidation.ts": "32d8fab69633338b75f92258608be77a4934aa99433809a7354396072dc93657",
    "source/dts-platform-webapp/src/analytics/pages/screens/screenSpec.ts": "b613bdda60c0d04030ab1ca67dba2eb8e6e896f43a69032d9d01b7ec74b3a564",
    "source/dts-platform-webapp/src/analytics/pages/screens/screenAuthoringIssues.ts": "394409d80639b1694a10e97bfd48faccf7de8c17c67db68b9621898b829efb75"
  },
  "scope": "Existing pure local shape validation and authoring issue rules only. No database access, data classification lookup, permission, backend save or publication is executed."
};
