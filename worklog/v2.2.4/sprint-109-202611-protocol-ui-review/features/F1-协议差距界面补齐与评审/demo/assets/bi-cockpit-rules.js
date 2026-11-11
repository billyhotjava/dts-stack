/* Existing pure project-cockpit view rules; fixed records only. */
window.DTS_BI_COCKPIT_RULES={query:(function(){const DEFAULT_PROJECT_COCKPIT_THEME = 'overview';
const VALID_THEMES = new Set([
    'overview',
    'execution',
    'risk',
    'tree',
    'support'
]);
function parseProjectCockpitTheme(value) {
    return value && VALID_THEMES.has(value) ? value : DEFAULT_PROJECT_COCKPIT_THEME;
}
function parseProjectCockpitQueryState(params) {
    return {
        theme: parseProjectCockpitTheme(params.get('theme')),
        majorProjectId: params.get('majorProjectId') ?? '',
        dateFrom: params.get('dateFrom') ?? '',
        dateTo: params.get('dateTo') ?? '',
        deptId: params.get('deptId') ?? '',
        riskLevel: params.get('riskLevel') ?? ''
    };
}
function resolveProjectCockpitEffectiveQueryState(state, publishedPeriod) {
    return {
        ...state,
        dateFrom: state.dateFrom || publishedPeriod?.periodStart || '',
        dateTo: state.dateTo || publishedPeriod?.periodEnd || ''
    };
}
function createProjectCockpitScopeResetPatch(_state) {
    return {
        majorProjectId: '',
        deptId: '',
        riskLevel: ''
    };
}
function parseProjectCockpitDrillParams(params) {
    return {
        drillTarget: params.get('drillTarget') ?? '',
        drillDept: params.get('drillDept') ?? '',
        drillReason: params.get('drillReason') ?? ''
    };
}
function serializeProjectCockpitQueryState(state) {
    const params = new URLSearchParams();
    params.set('theme', parseProjectCockpitTheme(state.theme));
    if (state.majorProjectId) params.set('majorProjectId', state.majorProjectId);
    if (state.dateFrom) params.set('dateFrom', state.dateFrom);
    if (state.dateTo) params.set('dateTo', state.dateTo);
    if (state.deptId) params.set('deptId', state.deptId);
    if (state.riskLevel) params.set('riskLevel', state.riskLevel);
    return params;
}
;return {parseProjectCockpitTheme,parseProjectCockpitQueryState,resolveProjectCockpitEffectiveQueryState,createProjectCockpitScopeResetPatch,parseProjectCockpitDrillParams,serializeProjectCockpitQueryState};}()),tree:(function(){function flattenProjectTree(tree) {
    const result = [];
    const visit = (node)=>{
        result.push(node);
        for (const child of node.children ?? []){
            visit(child);
        }
    };
    for (const node of tree){
        visit(node);
    }
    return result;
}
function findTreeNodeById(tree, id) {
    for (const node of tree){
        if ((node.id ?? "") === id) {
            return node;
        }
        const childMatch = findTreeNodeById(node.children ?? [], id);
        if (childMatch) {
            return childMatch;
        }
    }
    return null;
}
function buildBreadcrumb(tree, selectedId) {
    const path = [];
    const search = (nodes)=>{
        for (const node of nodes){
            const nodeId = node.id ?? "";
            if (nodeId === selectedId) {
                path.push({
                    id: nodeId,
                    name: node.name ?? "",
                    level: node.level ?? ""
                });
                return true;
            }
            if (node.children && node.children.length > 0) {
                if (search(node.children)) {
                    path.unshift({
                        id: nodeId,
                        name: node.name ?? "",
                        level: node.level ?? ""
                    });
                    return true;
                }
            }
        }
        return false;
    };
    search(tree);
    return path;
}
;return {flattenProjectTree,findTreeNodeById,buildBreadcrumb};}()),overview:(function(){function computeWeeklyKpiTrend(weekly, metricKey) {
    if (weekly.length < 2) return undefined;
    const current = weekly[weekly.length - 1];
    const previous = weekly[weekly.length - 2];
    const cur = Number(current[metricKey] ?? 0);
    const prev = Number(previous[metricKey] ?? 0);
    if (prev === 0 && cur === 0) return {
        rate: 0,
        direction: "flat"
    };
    if (prev === 0) return {
        rate: 1,
        direction: "up"
    };
    const rate = (cur - prev) / Math.abs(prev);
    if (rate === 0) return {
        rate: 0,
        direction: "flat"
    };
    return {
        rate: Math.abs(rate),
        direction: rate > 0 ? "up" : "down"
    };
}
function buildOverviewTrendSnapshot(kpis, ranking, alerts, weekly) {
    const sortedRanking = [
        ...ranking
    ].sort((left, right)=>{
        const leftRisk = (left.highRiskCount ?? 0) + (left.overdueCount ?? 0);
        const rightRisk = (right.highRiskCount ?? 0) + (right.overdueCount ?? 0);
        if (rightRisk !== leftRisk) {
            return rightRisk - leftRisk;
        }
        return (left.healthScore ?? 0) - (right.healthScore ?? 0);
    });
    const headlineRiskCard = kpis.find((item)=>item.key === "highRiskNodeCount") ?? kpis[0];
    const lastWeek = weekly[weekly.length - 1];
    return {
        headlineRiskLabel: headlineRiskCard?.label ?? "",
        headlineRiskValue: `${headlineRiskCard?.value ?? "0"}${headlineRiskCard?.unit ?? ""}`,
        topProjectName: sortedRanking[0]?.majorProjectName ?? "",
        topProjectRiskCount: (sortedRanking[0]?.highRiskCount ?? 0) + (sortedRanking[0]?.overdueCount ?? 0),
        alertCount: alerts.length,
        criticalAlertCount: alerts.filter((item)=>item.riskLevel === "高").length,
        lastWeekLabel: lastWeek?.weekLabel ?? "",
        lastWeekCompletionRate: lastWeek?.completionRate ?? 0
    };
}
;return {buildOverviewTrendSnapshot,computeWeeklyKpiTrend};}()),execution:(function(){function buildExecutionSnapshot(tasks, milestones, dueList, workload) {
    const overdueTasks = tasks.filter((item)=>item.isOverdue);
    const sortedMilestones = [
        ...milestones
    ].sort((left, right)=>String(left.planDate ?? "").localeCompare(String(right.planDate ?? "")));
    const busiestDept = [
        ...workload
    ].sort((left, right)=>{
        const rightScore = (right.activeCount ?? 0) * 10 + (right.overdueCount ?? 0) * 5 + (right.highRiskCount ?? 0) * 3;
        const leftScore = (left.activeCount ?? 0) * 10 + (left.overdueCount ?? 0) * 5 + (left.highRiskCount ?? 0) * 3;
        return rightScore - leftScore;
    })[0];
    return {
        overdueTaskCount: overdueTasks.length,
        maxDelayDays: overdueTasks.reduce((max, item)=>Math.max(max, item.delayDays ?? 0), 0),
        nextMilestoneName: sortedMilestones[0]?.name ?? "",
        dueSoonCount: dueList.length,
        busiestDept: busiestDept?.dept ?? ""
    };
}
;return {buildExecutionSnapshot};}()),support:(function(){const BATCH_STATUS_LABELS = {
    MODELED: "已构建",
    READY: "已构建",
    SUCCESS: "已完成",
    EMPTY: "无数据",
    DISABLED: "未配置",
    MODEL_NOT_INSTALLED: "待安装模型",
    SOURCE_BINDING_REQUIRED: "待关联来源",
    SOURCE_BINDING_MISMATCH: "来源配置不一致",
    AUTH_REQUIRED: "请先登录",
    PERMISSION_DENIED: "无查看权限",
    AUTHORIZATION_UNAVAILABLE: "权限核验暂不可用",
    RESTRICTED_SOURCE: "来源受限",
    SOURCE_NOT_RESOLVED: "待登记来源",
    SOURCE_CLASSIFICATION_MISSING: "待确认密级",
    QUERY_FAILED: "查询失败",
    "": "未提供"
};
function buildDataSupportSnapshot(lastUpdatedAt, batch, quality, coverage, missingChecklist, dataSources) {
    return {
        lastUpdatedAt,
        batchId: batch?.batchId ?? "",
        batchStatus: batch?.status ?? "",
        batchStatusLabel: BATCH_STATUS_LABELS[batch?.status ?? ""] || "待确认",
        coverageCount: coverage.length,
        pendingChecklistCount: missingChecklist.filter((item)=>String(item.status ?? "").includes("待")).length,
        latestSourceName: dataSources[dataSources.length - 1]?.name ?? "",
        issueCount: Number(quality?.issueCount ?? 0),
        unmappedSubprojectCount: Number(quality?.unmappedSubprojectCount ?? 0),
        unknownDelayReasonCount: Number(quality?.unknownDelayReasonCount ?? 0),
        issueRows: Number(batch?.issueRows ?? 0)
    };
}
;return {buildDataSupportSnapshot};}()),risk:(function(){const REASON_KEYS = [
    "technical",
    "quality",
    "change",
    "coordination",
    "supplier",
    "test",
    "archive",
    "normal"
];
function buildDelayReasonMatrixSummary(rows) {
    const normalizedRows = [
        ...rows
    ].map((row)=>{
        const dominantReason = REASON_KEYS.reduce((winner, current)=>{
            return (row[current] ?? 0) > (row[winner] ?? 0) ? current : winner;
        }, "technical");
        return {
            ...row,
            total: row.total ?? 0,
            dominantReason
        };
    }).sort((left, right)=>(right.total ?? 0) - (left.total ?? 0));
    return {
        rows: normalizedRows,
        maxTotal: normalizedRows.reduce((max, row)=>Math.max(max, row.total ?? 0), 0)
    };
}
;return {buildDelayReasonMatrixSummary};}()),gantt:(function(){function getGanttOwnerLabelPlacement(leftPercent, widthPercent) {
    const safeLeft = Math.max(0, Math.min(leftPercent, 100));
    const safeWidth = Math.max(widthPercent, 0);
    if (safeWidth >= 11) {
        return "inside";
    }
    return safeLeft + safeWidth > 82 ? "outside-left" : "outside-right";
}
function resolveGanttBaselineRange(source) {
    const startDate = source.baselineStartDate?.trim() || source.planDate?.trim();
    const endDate = source.baselineEndDate?.trim() || startDate;
    if (!startDate && !endDate) {
        return {};
    }
    if (!startDate) {
        return {
            startDate: endDate,
            endDate
        };
    }
    if (!endDate) {
        return {
            startDate,
            endDate: startDate
        };
    }
    return startDate <= endDate ? {
        startDate,
        endDate
    } : {
        startDate: endDate,
        endDate: startDate
    };
}
function resolveGanttSideTextStyle(sideTextColor) {
    const normalizedColor = sideTextColor?.trim();
    return normalizedColor ? {
        color: normalizedColor
    } : undefined;
}
const configText = (value)=>typeof value === "string" && value.trim() ? value.trim() : undefined;
const configNumber = (value, min, max)=>{
    const parsed = typeof value === "number" ? value : typeof value === "string" && value.trim() ? Number(value) : NaN;
    return Number.isFinite(parsed) ? Math.min(max, Math.max(min, parsed)) : undefined;
};
function resolveGanttStyleOptions(config) {
    const toneColors = {};
    for (const [tone, key] of [
        [
            "normal",
            "ganttNormalColor"
        ],
        [
            "warn",
            "ganttWarnColor"
        ],
        [
            "high",
            "ganttHighColor"
        ]
    ]){
        const color = configText(config[key]);
        if (color) toneColors[tone] = color;
    }
    return {
        toneColors: Object.keys(toneColors).length ? toneColors : undefined,
        headerBg: configText(config.ganttHeaderBg),
        rowBg: configText(config.ganttRowBg),
        leftWidth: configNumber(config.ganttLeftWidth, 200, 1600),
        rowHeight: configNumber(config.ganttRowHeight, 40, 160),
        barHeight: configNumber(config.ganttBarHeight, 8, 60),
        fontScale: configNumber(config.ganttFontScale, 0.6, 2),
        axisFontSize: configNumber(config.ganttAxisFontSize, 10, 40),
        labelFontSize: configNumber(config.ganttLabelFontSize, 10, 40)
    };
}
const configFlag = (value)=>value === true ? true : undefined;
function definedOnly(entries) {
    return Object.fromEntries(Object.entries(entries).filter(([, value])=>value !== undefined));
}
function resolveGanttViewOptions(config) {
    const columns = {};
    for (const [column, headerKey, hideKey, widthKey] of [
        [
            "unit",
            "ganttUnitHeader",
            "ganttHideUnitColumn",
            "ganttUnitColumnWidth"
        ],
        [
            "rate",
            "ganttRateHeader",
            "ganttHideRateColumn",
            "ganttRateColumnWidth"
        ],
        [
            "date",
            "ganttDateHeader",
            "ganttHideDateColumn",
            "ganttDateColumnWidth"
        ]
    ]){
        const options = definedOnly({
            header: configText(config[headerKey]),
            hidden: configFlag(config[hideKey]),
            width: configNumber(config[widthKey], 40, 400)
        });
        if (Object.keys(options).length) columns[column] = options;
    }
    const barLabel = config.ganttBarLabel;
    return {
        ...definedOnly({
            hideZoom: configFlag(config.ganttHideZoom),
            zoomLabel: configText(config.ganttZoomLabel),
            hideExpandButtons: configFlag(config.ganttHideExpandButtons),
            hideLegend: configFlag(config.ganttHideLegend),
            hideDateRange: configFlag(config.ganttHideDateRange),
            nameHeader: configText(config.ganttNameHeader),
            hideSubline: configFlag(config.ganttHideSubline),
            indent: configNumber(config.ganttIndent, 0, 60),
            barLabel: barLabel === "name" || barLabel === "none" ? barLabel : undefined,
            hideToday: configFlag(config.ganttHideToday),
            emptyText: configText(config.ganttEmptyText),
            noPlanText: configText(config.ganttNoPlanText)
        }),
        columns,
        colors: definedOnly({
            headerText: configText(config.ganttHeaderTextColor),
            text: configText(config.ganttTextColor),
            hoverBg: configText(config.ganttHoverBg),
            line: configText(config.ganttLineColor),
            today: configText(config.ganttTodayColor),
            barText: configText(config.ganttBarTextColor),
            toolbarText: configText(config.ganttToolbarTextColor)
        }),
        legendLabels: definedOnly({
            title: configText(config.ganttLegendTitle),
            normal: configText(config.ganttNormalLabel),
            warn: configText(config.ganttWarnLabel),
            high: configText(config.ganttHighLabel),
            today: configText(config.ganttTodayLabel)
        })
    };
}
const FLAT_COLUMN_LAYOUTS = {
    default: {
        width: 480,
        template: "1.4fr 0.9fr 0.9fr 0.9fr 0.7fr",
        columns: [
            {
                key: "task",
                label: "任务"
            },
            {
                key: "owner",
                label: "责任人"
            },
            {
                key: "planEnd",
                label: "计划"
            },
            {
                key: "actualEnd",
                label: "实际"
            },
            {
                key: "delay",
                label: "延期"
            }
        ]
    },
    planRange: {
        width: 600,
        template: "1.3fr 0.7fr 0.85fr 0.85fr 0.85fr 0.55fr",
        columns: [
            {
                key: "task",
                label: "任务"
            },
            {
                key: "owner",
                label: "责任人"
            },
            {
                key: "planStart",
                label: "计划开始"
            },
            {
                key: "planEnd",
                label: "计划完成"
            },
            {
                key: "actualEnd",
                label: "实际完成"
            },
            {
                key: "delay",
                label: "延期"
            }
        ]
    }
};
function resolveGanttFlatColumns(mode) {
    return mode === "planRange" ? FLAT_COLUMN_LAYOUTS.planRange : FLAT_COLUMN_LAYOUTS.default;
}
const GANTT_LEGEND_KEYS = [
    "plan",
    "actual",
    "baseline",
    "milestone",
    "today"
];
function resolveGanttLegend(items) {
    if (!Array.isArray(items)) return GANTT_LEGEND_KEYS;
    const wanted = new Set(items.filter((item)=>typeof item === "string"));
    const picked = GANTT_LEGEND_KEYS.filter((key)=>wanted.has(key));
    return picked.length ? picked : GANTT_LEGEND_KEYS;
}
;return {resolveGanttFlatColumns,resolveGanttBaselineRange,getGanttOwnerLabelPlacement};}())};
window.DTS_BI_COCKPIT_RULES_META={"source_files_sha256":{"source/dts-platform-webapp/src/analytics/pages/project-cockpit/projectCockpitQueryState.ts":"cdd7bc3da85d74d0927f13a230467441b88a605e5998d0dcfeb8d902378e2b86","source/dts-platform-webapp/src/analytics/pages/project-cockpit/views/majorProjectTreeView.helpers.ts":"95a669106d536831a885e44fc6d75d0460691debade0d10a41fc9ce29293bc87","source/dts-platform-webapp/src/analytics/pages/project-cockpit/views/overviewTrendView.helpers.ts":"ef11cfeecf1acfadc156d5fb7e0963f4bc0811c333e2f294a4c1b1d215e4bc8f","source/dts-platform-webapp/src/analytics/pages/project-cockpit/views/executionView.helpers.ts":"c2db2431d3edbff94b2848b7173069c5a32816813953bd1c11b6a05cc6448c03","source/dts-platform-webapp/src/analytics/pages/project-cockpit/views/dataSupportView.helpers.ts":"25dd70598e5512788d7a6870cd80c63d995fb6d8a20babe10d57a996c4c577b2","source/dts-platform-webapp/src/analytics/pages/project-cockpit/views/riskAttributionView.helpers.ts":"621d484cf638b3ce4c1185fe2b7ee22fd57b4151224617afaf829fdc6c9c9899","source/dts-platform-webapp/src/analytics/pages/project-cockpit/components/projectGanttBoard.helpers.ts":"5eb51bbb34049974b9960a8526d45ad3fdc6649e679528bf08978cd4bb04a1c8"},"chrome95_adaptations":["weekly.at(-1) => weekly[weekly.length - 1]","dataSources.at(-1) => dataSources[dataSources.length - 1]"],"scope":"Pure query/tree/snapshot/layout helpers; no API, project computation, authorization or period publication."};
