/* Existing pure semantic graph/tree/role definitions; no product API client. */
window.DTS_BI_SEMANTIC_RULES={graph:(function(){function asArray(value) {
    return Array.isArray(value) ? value : [];
}
function readId(value) {
    if (typeof value === "string") return value;
    if (typeof value === "number") return String(value);
    return "";
}
function readLabel(value, fallback) {
    return String(value.label ?? value.display_name ?? value.name ?? value.id ?? fallback);
}
function buildModelMap(models) {
    const map = new Map();
    for (const model of models){
        const id = readId(model.id);
        if (id) {
            map.set(id, model);
        }
    }
    return map;
}
function buildSemanticJoinOptions(models, baseModelId, selectedJoinTargets) {
    if (!baseModelId) {
        return [];
    }
    const modelMap = buildModelMap(models);
    const sourceIds = [
        baseModelId,
        ...selectedJoinTargets
    ].filter(Boolean);
    const seen = new Set();
    const options = [];
    for (const sourceId of sourceIds){
        const sourceModel = modelMap.get(sourceId);
        if (!sourceModel) {
            continue;
        }
        for (const join of asArray(sourceModel.joins)){
            const targetId = readId(join.to);
            if (!targetId || targetId === baseModelId) {
                continue;
            }
            const dedupeKey = `${sourceId}->${targetId}`;
            if (seen.has(dedupeKey)) {
                continue;
            }
            seen.add(dedupeKey);
            const targetModel = modelMap.get(targetId);
            options.push({
                sourceId,
                sourceLabel: String(sourceModel.label ?? sourceModel.id ?? sourceId),
                targetId,
                targetLabel: targetModel ? String(targetModel.label ?? targetModel.id ?? targetId) : readLabel(join, targetId),
                joinType: String(join.type ?? "many_to_one"),
                relationship: String(join.relationship ?? "left"),
                path: typeof join.path === "string" ? join.path : undefined,
                description: typeof join.description === "string" ? join.description : undefined,
                approvalRequired: Boolean(join.approval_required),
                fanoutWarning: Boolean(join.fanout_warning)
            });
        }
    }
    return options.sort((left, right)=>{
        const bySource = left.sourceLabel.localeCompare(right.sourceLabel, "zh-CN");
        if (bySource !== 0) {
            return bySource;
        }
        return left.targetLabel.localeCompare(right.targetLabel, "zh-CN");
    });
}
function buildSemanticCanvasGraph(models, baseModelId, selectedJoinTargets) {
    if (!baseModelId) {
        return {
            nodes: [],
            edges: [],
            joinOptions: []
        };
    }
    const modelMap = buildModelMap(models);
    const joinOptions = buildSemanticJoinOptions(models, baseModelId, selectedJoinTargets);
    const selectedSet = new Set(selectedJoinTargets);
    const visibleIds = new Set([
        baseModelId
    ]);
    const levelById = new Map([
        [
            baseModelId,
            0
        ]
    ]);
    for (const option of joinOptions){
        visibleIds.add(option.sourceId);
        visibleIds.add(option.targetId);
    }
    let changed = true;
    while(changed){
        changed = false;
        for (const option of joinOptions){
            const sourceLevel = levelById.get(option.sourceId);
            if (sourceLevel == null) {
                continue;
            }
            const targetLevel = sourceLevel + 1;
            const current = levelById.get(option.targetId);
            if (current == null || targetLevel < current) {
                levelById.set(option.targetId, targetLevel);
                changed = true;
            }
        }
    }
    const levelGroups = new Map();
    for (const nodeId of visibleIds){
        const level = levelById.get(nodeId) ?? (nodeId === baseModelId ? 0 : 1);
        const group = levelGroups.get(level) ?? [];
        group.push(nodeId);
        levelGroups.set(level, group);
    }
    const nodes = [];
    for (const [level, ids] of [
        ...levelGroups.entries()
    ].sort((left, right)=>left[0] - right[0])){
        const sortedIds = [
            ...ids
        ].sort((left, right)=>{
            const leftSelected = selectedSet.has(left);
            const rightSelected = selectedSet.has(right);
            if (leftSelected !== rightSelected) {
                return leftSelected ? -1 : 1;
            }
            const leftLabel = String(modelMap.get(left)?.label ?? left);
            const rightLabel = String(modelMap.get(right)?.label ?? right);
            return leftLabel.localeCompare(rightLabel, "zh-CN");
        });
        const topOffset = (sortedIds.length - 1) * 132 / 2;
        sortedIds.forEach((id, index)=>{
            const model = modelMap.get(id);
            nodes.push({
                id,
                label: String(model?.label ?? model?.id ?? id),
                subjectArea: String(model?.subject_area ?? "未分域"),
                securityLevel: String(model?.security_level ?? "INTERNAL"),
                metricCount: asArray(model?.metrics).length,
                dimensionCount: asArray(model?.dimensions).length,
                state: id === baseModelId ? "base" : selectedSet.has(id) ? "selected" : "candidate",
                x: level * 270,
                y: index * 132 - topOffset
            });
        });
    }
    const edges = joinOptions.map((option)=>({
            id: `${option.sourceId}->${option.targetId}`,
            source: option.sourceId,
            target: option.targetId,
            label: option.joinType,
            selected: selectedSet.has(option.targetId),
            approvalRequired: option.approvalRequired,
            fanoutWarning: option.fanoutWarning
        }));
    return {
        nodes,
        edges,
        joinOptions
    };
}
;return {buildSemanticJoinOptions,buildSemanticCanvasGraph};}()),tree:(function(){function asArray(value) {
    return Array.isArray(value) ? value : [];
}
function readId(value) {
    if (typeof value === "string") return value;
    if (typeof value === "number") return String(value);
    return "";
}
function readLabel(value, fallback) {
    return String(value.label ?? value.display_name ?? value.name ?? value.id ?? fallback);
}
function normalizeSearchText(value) {
    return value.trim().toLowerCase();
}
function buildFieldKey(kind, fieldId) {
    return `${kind}:${fieldId}`;
}
function buildFieldNodes(model, fieldKind, selectedSet) {
    const modelId = readId(model.id);
    const modelLabel = String(model.label ?? model.id ?? modelId);
    const subjectArea = String(model.subject_area ?? "未分域");
    const source = fieldKind === "metric" ? model.metrics : model.dimensions;
    const fields = asArray(source);
    const nodes = [];
    for (const field of fields){
        const fieldId = readId(field.id);
        if (!fieldId) {
            continue;
        }
        const label = readLabel(field, fieldId);
        const description = typeof field.description === "string" ? field.description : undefined;
        nodes.push({
            key: buildFieldKey(fieldKind, fieldId),
            type: "field",
            label,
            searchText: normalizeSearchText([
                label,
                fieldId,
                description,
                modelLabel,
                subjectArea
            ].filter(Boolean).join(" ")),
            modelId,
            fieldId,
            fieldKind,
            description,
            selected: selectedSet.has(fieldId)
        });
    }
    return nodes.sort((left, right)=>{
        if (left.selected !== right.selected) {
            return left.selected ? -1 : 1;
        }
        return left.label.localeCompare(right.label, "zh-CN");
    });
}
function buildSemanticFieldExplorerTree(models, selectedModelIds, baseModelId, selectedMeasures, selectedDimensions) {
    const visibleModelIds = new Set(selectedModelIds.filter(Boolean));
    if (visibleModelIds.size === 0) {
        return [];
    }
    const selectedMeasureSet = new Set(selectedMeasures);
    const selectedDimensionSet = new Set(selectedDimensions);
    const subjectMap = new Map();
    for (const model of models){
        const modelId = readId(model.id);
        if (!modelId || !visibleModelIds.has(modelId)) {
            continue;
        }
        const metricNodes = buildFieldNodes(model, "metric", selectedMeasureSet);
        const dimensionNodes = buildFieldNodes(model, "dimension", selectedDimensionSet);
        const modelChildren = [];
        if (metricNodes.length > 0) {
            modelChildren.push({
                key: `group:${modelId}:metric`,
                type: "group",
                label: "指标",
                searchText: "指标 metric",
                modelId,
                fieldKind: "metric",
                count: metricNodes.length,
                selectedCount: metricNodes.filter((item)=>item.selected).length,
                children: metricNodes
            });
        }
        if (dimensionNodes.length > 0) {
            modelChildren.push({
                key: `group:${modelId}:dimension`,
                type: "group",
                label: "维度",
                searchText: "维度 dimension",
                modelId,
                fieldKind: "dimension",
                count: dimensionNodes.length,
                selectedCount: dimensionNodes.filter((item)=>item.selected).length,
                children: dimensionNodes
            });
        }
        const subjectArea = String(model.subject_area ?? "未分域");
        const modelLabel = String(model.label ?? model.id ?? modelId);
        const modelNode = {
            key: `model:${modelId}`,
            type: "model",
            label: modelLabel,
            searchText: normalizeSearchText([
                modelLabel,
                modelId,
                subjectArea,
                model.description
            ].filter(Boolean).join(" ")),
            modelId,
            securityLevel: String(model.security_level ?? "INTERNAL"),
            isBase: modelId === baseModelId,
            metricCount: metricNodes.length,
            dimensionCount: dimensionNodes.length,
            selectedCount: metricNodes.filter((item)=>item.selected).length + dimensionNodes.filter((item)=>item.selected).length,
            children: modelChildren
        };
        const subjectNodes = subjectMap.get(subjectArea) ?? [];
        subjectNodes.push(modelNode);
        subjectMap.set(subjectArea, subjectNodes);
    }
    return [
        ...subjectMap.entries()
    ].sort((left, right)=>left[0].localeCompare(right[0], "zh-CN")).map(([subjectArea, subjectNodes])=>{
        const sortedChildren = [
            ...subjectNodes
        ].sort((left, right)=>{
            if (left.isBase !== right.isBase) {
                return left.isBase ? -1 : 1;
            }
            return left.label.localeCompare(right.label, "zh-CN");
        });
        return {
            key: `subject:${subjectArea}`,
            type: "subject",
            label: subjectArea,
            searchText: normalizeSearchText(subjectArea),
            count: sortedChildren.reduce((total, node)=>total + (node.metricCount ?? 0) + (node.dimensionCount ?? 0), 0),
            selectedCount: sortedChildren.reduce((total, node)=>total + (node.selectedCount ?? 0), 0),
            children: sortedChildren
        };
    });
}
function filterSemanticFieldExplorerTree(nodes, keyword) {
    const normalizedKeyword = normalizeSearchText(keyword);
    if (!normalizedKeyword) {
        return nodes;
    }
    const visit = (node)=>{
        const children = node.children?.map(visit).filter((item)=>Boolean(item)) ?? [];
        const matchedSelf = node.searchText.includes(normalizedKeyword);
        if (!matchedSelf && children.length === 0) {
            return null;
        }
        return {
            ...node,
            children: children.length > 0 ? children : undefined
        };
    };
    return nodes.map(visit).filter((item)=>Boolean(item));
}
function collectSemanticFieldExplorerExpandedKeys(nodes) {
    const keys = [];
    const visit = (node)=>{
        if (node.type !== "field") {
            keys.push(node.key);
        }
        for (const child of node.children ?? []){
            visit(child);
        }
    };
    for (const node of nodes){
        visit(node);
    }
    return keys;
}
;return {buildSemanticFieldExplorerTree,filterSemanticFieldExplorerTree,collectSemanticFieldExplorerExpandedKeys};}()),access:(function(){
const SEMANTIC_MODELING_MENU_PATHS = [
    "/bi/card/new",
    "/bi/questions/new",
    "/bi/questions",
    "/bi/explore",
    "/bi/virtual-datasets/new",
    "/bi/virtual-datasets"
];
const SEMANTIC_PROMOTION_ROLES = new Set([
    "ADMIN",
    "OP_ADMIN",
    "INST_DATA_OWNER",
    "DEPT_DATA_OWNER",
    "BI_DATA_ENGINEER"
]);
function normalizedRole(value) {
    return String(value || "").trim().toUpperCase().replace(/^ROLE_/, "");
}
function hasMenuPath(menus, path) {
    return Boolean(findMenuByPath(menus, path) || findBestMenuMatch(menus, path));
}
function hasSemanticModelingMenuAccess(menus) {
    if (!Array.isArray(menus) || menus.length === 0) {
        return false;
    }
    return SEMANTIC_MODELING_MENU_PATHS.some((path)=>hasMenuPath(menus, path));
}
function canPromoteSemanticModel(roles) {
    return Array.isArray(roles) && roles.some((role)=>SEMANTIC_PROMOTION_ROLES.has(normalizedRole(role)));
}
{ SEMANTIC_MODELING_MENU_PATHS, SEMANTIC_PROMOTION_ROLES };
;return {SEMANTIC_MODELING_MENU_PATHS,SEMANTIC_PROMOTION_ROLES,canPromoteSemanticModel};}())};
window.DTS_BI_SEMANTIC_RULES_META={"source_files_sha256":{"source/dts-platform-webapp/src/analytics/pages/semantic/semanticCanvas.helpers.ts":"440c5dc89c8ba3640b004713b0a06d9fea6b3ee59b684189c237bd81a321c7f5","source/dts-platform-webapp/src/analytics/pages/semantic/semanticFieldExplorer.helpers.ts":"07fee45ddd9bb3883e10ba24187b382c063bbead4434ec4dd502d0de9a308007","source/dts-platform-webapp/src/analytics/pages/semantic/semanticAccess.ts":"0d2232971a7a36335708c827e15b04ffa9ff5c8c04f59fd071a2b9566439fe7e"},"scope":"Existing pure view models and role rules only. No data query, authorization or publication performed."};
