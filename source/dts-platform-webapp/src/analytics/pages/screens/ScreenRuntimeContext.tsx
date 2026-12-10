import { createContext, useContext, useEffect, useMemo, useRef, useState, type CSSProperties, type ReactNode } from 'react';
import type { ScreenViewerScope } from '../../api/analyticsApi';
import type { ScreenConfig, ScreenGlobalVariable, VisibilityActionMode } from './types';
import { useDrillView, type DrillViewState } from './hooks/useDrillView';
import {
    EMPTY_ORG_SHORT_NAME_MAP,
    formatOrgShortName,
    getCachedOrgShortNameMap,
    loadOrgShortNameMap,
    type OrgShortNameMap,
} from './renderers/shared/orgShortName';
import './ScreenRuntimeShell.css';

const DEPT_VARIABLE_KEYS = new Set([
    'deptid',
    'dept_id',
    'deptcode',
    'dept_code',
    'dept',
    'deptname',
    'dept_name',
    'department',
    'departmentcode',
    'department_code',
    'departmentname',
    'department_name',
    'filterdept',
    'filter_dept',
    'leaddept',
    'lead_dept',
    'respunit',
    'resp_unit',
    'ownerdept',
    'owner_dept',
    'ownerdeptcode',
    'owner_dept_code',
    'orgcode',
    'org_code',
    'orgname',
    'org_name',
    'unitcode',
    'unit_code',
    'unitname',
    'unit_name',
    'researchlab',
    'research_lab',
]);

export function isDepartmentVariableKey(key?: string | null): boolean {
    if (!key) return false;
    return DEPT_VARIABLE_KEYS.has(String(key).trim().toLowerCase().replace(/-/g, '_'));
}

export function formatViewerScopeBadgeText(
    viewerScope?: ScreenViewerScope | null,
    orgShortNameMap?: OrgShortNameMap | null,
): string | null {
    if (!viewerScope) return null;
    if (viewerScope.scope === 'ALL') {
        return '数据范围：全所';
    }
    if (viewerScope.scope === 'DEPTS') {
        const names = (viewerScope.deptCodes || [])
            .map((code) => {
                const raw = viewerScope.deptLabels?.[code] || code;
                return formatOrgShortName(raw, orgShortNameMap);
            })
            .filter(Boolean);
        if (names.length === 0) return '数据范围：无可用部门';
        if (names.length <= 3) return `数据范围：${names.join('、')}`;
        return `数据范围：${names.slice(0, 3).join('、')} 等 ${names.length} 个部门`;
    }
    return '数据范围：无权限';
}

export function ViewerScopeBadge({
    viewerScope,
    className,
    style,
}: {
    viewerScope: ScreenViewerScope;
    className?: string;
    style?: CSSProperties;
}) {
    const { orgShortNameMap } = useScreenRuntime();
    const displayText = formatViewerScopeBadgeText(viewerScope, orgShortNameMap);
    const fullText = formatViewerScopeBadgeText(viewerScope);
    if (!displayText) return null;
    return (
        <span
            className={className}
            style={style}
            title={fullText && fullText !== displayText ? fullText : undefined}
        >
            {displayText}
        </span>
    );
}

export type RuntimeEventKind =
    | 'variable'
    | 'filter'
    | 'interaction'
    | 'drill-down'
    | 'drill-up'
    | 'jump'
    | 'action'
    | 'panel'
    | 'intent'
    | 'highlight'
    | 'visibility'
    | 'switch-page'
    | 'refresh'
    | 'timer';

export interface RuntimeHighlightState {
    sourceComponentId: string;
    /** Optional target filter; empty/undefined applies to all components on the canvas. */
    targetComponentIds?: string[];
    value: string;
    seriesName?: string;
    mode: 'highlight' | 'select';
    at: number;
}

export interface RuntimeActionPanelState {
    open: boolean;
    title: string;
    body: string;
    source?: string;
}

export interface RuntimeVariableEvent {
    id: number;
    at: string;
    kind: RuntimeEventKind;
    key: string;
    value: string;
    source?: string;
    meta?: string;
}

export interface ScreenRuntimeMeta {
    accessMode?: 'private' | 'public';
    publicScreenUuid?: string;
    /** Screen being shown; card widgets send it so their cards follow the screen's access. */
    screenId?: number;
    /** Sprint-109 F5: 'published' routes component queries to server-persisted version + viewer scope. */
    screenMode?: 'draft' | 'published';
    /** Sprint-109 F5: viewer's resolved department scope on this screen. */
    viewerScope?: ScreenViewerScope;
}

/** Runtime meta for a signed-in screen page; undefined when the route id is not a saved screen. */
export function screenRuntimeMetaFor(routeId?: string): ScreenRuntimeMeta | undefined {
    const screenId = Number(routeId);
    return Number.isInteger(screenId) && screenId > 0 ? { screenId } : undefined;
}

interface ScreenRuntimeContextValue {
    definitions: ScreenGlobalVariable[];
    values: Record<string, string>;
    panel: RuntimeActionPanelState;
    runtimeMeta?: ScreenRuntimeMeta;
    orgShortNameMap: OrgShortNameMap;
    drillView: DrillViewState;
    /** Currently highlighted or selected item from a component interaction (Sprint113 S9/T02). */
    highlightedItem: RuntimeHighlightState | null;
    /** Runtime visibility overrides triggered by toggle-visibility actions (true = explicitly shown, false = explicitly hidden). */
    visibilityOverrides: Record<string, boolean>;
    /** Derived runtime hidden-component map for backward compatibility (true = hidden). */
    hiddenComponentIds: Record<string, boolean>;
    /** Active screen page ID updated by switch-page actions. */
    activePageId: string | null;
    /** Per-component refresh counters incremented by trigger-refresh actions. */
    refreshTicks: Record<string, number>;
    /** Runtime timer execution pause flag for timer-triggered actions (Sprint113 GAP-20). */
    timersPaused: boolean;
    getEvents: () => RuntimeVariableEvent[];
    setVariable: (key: string, value: string, source?: string) => void;
    setHighlight: (next: Omit<RuntimeHighlightState, 'at'> | null) => void;
    setComponentVisibility: (componentIds: string[], mode: VisibilityActionMode, source?: string) => void;
    switchPage: (pageId: string, source?: string) => void;
    triggerRefresh: (componentIds: string[], source?: string) => void;
    setTimersPaused: (paused: boolean, source?: string) => void;
    toggleTimersPaused: (source?: string) => void;
    openPanel: (title: string, body: string, source?: string) => void;
    closePanel: () => void;
    trackEvent: (event: Omit<RuntimeVariableEvent, 'id' | 'at'>) => void;
}

const emptyPanel: RuntimeActionPanelState = {
    open: false,
    title: '',
    body: '',
};

const emptyDrillView: DrillViewState = {
    activeViewId: null,
    breadcrumbs: [],
    drillToView: () => {},
    navigateToLevel: () => {},
    navigateToRoot: () => {},
    depth: 0,
    currentParams: {},
};

const emptyValue: ScreenRuntimeContextValue = {
    definitions: [],
    values: {},
    panel: emptyPanel,
    runtimeMeta: undefined,
    orgShortNameMap: EMPTY_ORG_SHORT_NAME_MAP,
    drillView: emptyDrillView,
    highlightedItem: null,
    visibilityOverrides: {},
    hiddenComponentIds: {},
    activePageId: null,
    refreshTicks: {},
    timersPaused: false,
    getEvents: () => [],
    setVariable: () => {},
    setHighlight: () => {},
    setComponentVisibility: () => {},
    switchPage: () => {},
    triggerRefresh: () => {},
    setTimersPaused: () => {},
    toggleTimersPaused: () => {},
    openPanel: () => {},
    closePanel: () => {},
    trackEvent: () => {},
};

const ScreenRuntimeContext = createContext<ScreenRuntimeContextValue>(emptyValue);

function normalizeDefinitions(definitions: ScreenGlobalVariable[] | undefined): ScreenGlobalVariable[] {
    if (!Array.isArray(definitions)) return [];
    const dedup = new Map<string, ScreenGlobalVariable>();
    for (const item of definitions) {
        const key = typeof item?.key === 'string' ? item.key.trim() : '';
        if (!key) continue;
        dedup.set(key, {
            key,
            label: (item.label || key).trim(),
            type: item.type === 'number' || item.type === 'date' ? item.type : 'string',
            defaultValue: item.defaultValue ?? '',
            description: item.description,
            dependsOn: item.dependsOn,
        });
    }
    return Array.from(dedup.values());
}

function inferEventKindBySource(source?: string): RuntimeEventKind {
    const normalized = String(source || '').trim().toLowerCase();
    if (!normalized) return 'variable';
    if (normalized.startsWith('filter-') || normalized.startsWith('map-')) return 'filter';
    if (normalized.startsWith('interaction:')) return 'interaction';
    if (normalized.startsWith('action:')) return 'action';
    if (normalized.startsWith('panel:')) return 'panel';
    if (normalized.startsWith('intent:')) return 'intent';
    if (normalized.startsWith('drill:')) return 'drill-down';
    return 'variable';
}

export function buildInitialVisibilityMap(
    screen?: Pick<ScreenConfig, 'components' | 'pages'> | null,
): Record<string, boolean> {
    const map: Record<string, boolean> = {};
    if (!screen) return map;
    for (const comp of screen.components ?? []) {
        if (comp?.id) {
            map[comp.id] = comp.visible !== false;
        }
    }
    for (const page of screen.pages ?? []) {
        for (const comp of page?.components ?? []) {
            if (comp?.id) {
                map[comp.id] = comp.visible !== false;
            }
        }
    }
    return map;
}

export function ScreenRuntimeProvider({
    definitions,
    runtimeMeta,
    initialVisibilityById,
    orgShortNameMap: orgShortNameMapOverride,
    onDrillViewChange,
    onPageSwitch,
    children,
}: {
    definitions?: ScreenGlobalVariable[];
    runtimeMeta?: ScreenRuntimeMeta;
    /** Initial authored component visibility map (id -> visible), so toggle can reveal visible:false components. */
    initialVisibilityById?: Record<string, boolean>;
    orgShortNameMap?: OrgShortNameMap;
    onDrillViewChange?: (viewId: string | null) => void;
    onPageSwitch?: (pageId: string) => void;
    children: ReactNode;
}) {
    const normalizedDefinitions = useMemo(() => normalizeDefinitions(definitions), [definitions]);
    const [values, setValues] = useState<Record<string, string>>({});
    const [events, setEvents] = useState<RuntimeVariableEvent[]>([]);
    const [highlightedItem, setHighlightedItem] = useState<RuntimeHighlightState | null>(null);
    const [visibilityOverrides, setVisibilityOverrides] = useState<Record<string, boolean>>({});
    const initialVisibilityRef = useRef<Record<string, boolean>>(initialVisibilityById ?? {});
    initialVisibilityRef.current = initialVisibilityById ?? {};
    const hiddenComponentIds = useMemo<Record<string, boolean>>(() => {
        const out: Record<string, boolean> = {};
        for (const [id, visible] of Object.entries(visibilityOverrides)) {
            out[id] = !visible;
        }
        return out;
    }, [visibilityOverrides]);
    const [activePageId, setActivePageId] = useState<string | null>(null);
    const [refreshTicks, setRefreshTicks] = useState<Record<string, number>>({});
    const [timersPaused, setTimersPausedState] = useState<boolean>(false);
    const [loadedOrgShortNameMap, setLoadedOrgShortNameMap] = useState<OrgShortNameMap>(() =>
        orgShortNameMapOverride ?? getCachedOrgShortNameMap(),
    );
    const orgShortNameMap = orgShortNameMapOverride ?? loadedOrgShortNameMap;
    const rawDrillView = useDrillView();
    const drillValueSnapshotsRef = useRef<Record<string, string>[]>([]);
    const onDrillViewChangeRef = useRef(onDrillViewChange);
    const onPageSwitchRef = useRef(onPageSwitch);
    const hasEnteredDrillViewRef = useRef(false);
    onDrillViewChangeRef.current = onDrillViewChange;
    onPageSwitchRef.current = onPageSwitch;
    const [panel, setPanel] = useState<RuntimeActionPanelState>(emptyPanel);

    useEffect(() => {
        if (orgShortNameMapOverride) {
            return;
        }
        let cancelled = false;
        void loadOrgShortNameMap().then((nextMap) => {
            if (cancelled) return;
            setLoadedOrgShortNameMap((prev) => (prev.size === 0 && nextMap.size === 0 ? prev : nextMap));
        });
        return () => {
            cancelled = true;
        };
    }, [orgShortNameMapOverride]);

    // Phase 1.5: use ref for events so context consumers don't re-render on every event
    const eventsRef = useRef(events);
    eventsRef.current = events;

    useEffect(() => {
        const viewerScope = runtimeMeta?.viewerScope;
        const allowedDeptTokens =
            viewerScope?.scope === 'DEPTS'
                ? new Set<string>([
                      ...(viewerScope.deptCodes || []),
                      ...Object.values(viewerScope.deptLabels || {}),
                  ].map((v) => String(v || '').trim()).filter(Boolean))
                : null;
        setValues((prev) => {
            const next: Record<string, string> = {};
            for (const def of normalizedDefinitions) {
                const prevValue = prev[def.key];
                let candidate = prevValue ?? (def.defaultValue ?? '');
                if (
                    allowedDeptTokens &&
                    isDepartmentVariableKey(def.key) &&
                    candidate.trim().length > 0 &&
                    !allowedDeptTokens.has(candidate.trim())
                ) {
                    candidate = '';
                }
                next[def.key] = candidate;
            }
            return next;
        });
    }, [normalizedDefinitions, runtimeMeta?.viewerScope]);

    useEffect(() => {
        setTimersPausedState(false);
        setVisibilityOverrides({});
    }, [runtimeMeta?.screenId]);

    useEffect(() => {
        if (rawDrillView.activeViewId !== null) {
            hasEnteredDrillViewRef.current = true;
        }
        if (hasEnteredDrillViewRef.current) {
            onDrillViewChangeRef.current?.(rawDrillView.activeViewId);
        }
    }, [rawDrillView.activeViewId]);

    const drillView = useMemo<DrillViewState>(() => ({
        ...rawDrillView,
        drillToView: (viewId, label, params = {}) => {
            drillValueSnapshotsRef.current[rawDrillView.depth] = { ...values };
            drillValueSnapshotsRef.current.length = rawDrillView.depth + 1;
            setValues((prev) => ({ ...prev, ...params }));
            rawDrillView.drillToView(viewId, label, params);
        },
        navigateToLevel: (index) => {
            const targetDepth = Math.max(0, Math.min(index, rawDrillView.depth));
            if (targetDepth >= rawDrillView.depth) return;
            const snapshot = drillValueSnapshotsRef.current[targetDepth];
            if (snapshot) setValues({ ...snapshot });
            drillValueSnapshotsRef.current.length = targetDepth;
            rawDrillView.navigateToLevel(targetDepth);
        },
        navigateToRoot: () => {
            if (rawDrillView.depth > 0) {
                const snapshot = drillValueSnapshotsRef.current[0];
                if (snapshot) setValues({ ...snapshot });
            }
            drillValueSnapshotsRef.current = [];
            rawDrillView.navigateToRoot();
        },
    }), [rawDrillView, values]);

    const contextValue = useMemo<ScreenRuntimeContextValue>(() => ({
        definitions: normalizedDefinitions,
        values,
        panel,
        runtimeMeta,
        orgShortNameMap,
        drillView,
        highlightedItem,
        visibilityOverrides,
        hiddenComponentIds,
        activePageId,
        refreshTicks,
        timersPaused,
        getEvents: () => eventsRef.current,
        trackEvent: (event) => {
            const safeKey = (event.key || '').trim() || '__event__';
            setEvents((prev) => {
                const next: RuntimeVariableEvent = {
                    id: prev.length > 0 ? prev[0].id + 1 : 1,
                    at: new Date().toISOString(),
                    kind: event.kind,
                    key: safeKey,
                    value: String(event.value ?? ''),
                    source: event.source?.trim() || undefined,
                    meta: event.meta?.trim() || undefined,
                };
                return [next, ...prev].slice(0, 100);
            });
        },
        setVariable: (key: string, value: string, source?: string) => {
            const safeKey = (key || '').trim();
            if (!safeKey) return;
            // Cascade: clear dependent variables when parent changes
            const dependents = normalizedDefinitions
                .filter((v) => v.dependsOn === safeKey)
                .map((v) => v.key);
            setValues((prev) => {
                const next = { ...prev, [safeKey]: value };
                for (const dep of dependents) {
                    next[dep] = '';
                }
                return next;
            });
            setEvents((prev) => {
                const next: RuntimeVariableEvent = {
                    id: prev.length > 0 ? prev[0].id + 1 : 1,
                    at: new Date().toISOString(),
                    kind: inferEventKindBySource(source),
                    key: safeKey,
                    value: String(value ?? ''),
                    source: source?.trim() || undefined,
                };
                return [next, ...prev].slice(0, 100);
            });
        },
        setHighlight: (next) => {
            if (!next || !String(next.value ?? '').trim()) {
                setHighlightedItem(null);
                return;
            }
            setHighlightedItem({
                ...next,
                value: String(next.value).trim(),
                at: Date.now(),
            });
        },
        setComponentVisibility: (componentIds: string[], mode: VisibilityActionMode, source?: string) => {
            const cleanIds = componentIds.map((id) => String(id || '').trim()).filter(Boolean);
            if (cleanIds.length === 0) return;
            setVisibilityOverrides((prev) => {
                const next = { ...prev };
                for (const id of cleanIds) {
                    if (mode === 'show') {
                        next[id] = true;
                    } else if (mode === 'hide') {
                        next[id] = false;
                    } else {
                        const currentlyVisible = prev[id] !== undefined
                            ? prev[id]
                            : (initialVisibilityRef.current[id] ?? true);
                        next[id] = !currentlyVisible;
                    }
                }
                return next;
            });
            setEvents((prev) => {
                const next: RuntimeVariableEvent = {
                    id: prev.length > 0 ? prev[0].id + 1 : 1,
                    at: new Date().toISOString(),
                    kind: 'visibility',
                    key: mode,
                    value: cleanIds.join(','),
                    source: source?.trim() || undefined,
                };
                return [next, ...prev].slice(0, 100);
            });
        },
        switchPage: (pageId: string, source?: string) => {
            const cleanId = String(pageId || '').trim();
            if (!cleanId) return;
            setActivePageId(cleanId);
            if (onPageSwitchRef.current) {
                onPageSwitchRef.current(cleanId);
            } else {
                onDrillViewChangeRef.current?.(cleanId);
            }
            setEvents((prev) => {
                const next: RuntimeVariableEvent = {
                    id: prev.length > 0 ? prev[0].id + 1 : 1,
                    at: new Date().toISOString(),
                    kind: 'switch-page',
                    key: 'activePageId',
                    value: cleanId,
                    source: source?.trim() || undefined,
                };
                return [next, ...prev].slice(0, 100);
            });
        },
        triggerRefresh: (componentIds: string[], source?: string) => {
            const cleanIds = componentIds.map((id) => String(id || '').trim()).filter(Boolean);
            const targets = cleanIds.length > 0 ? cleanIds : ['*'];
            setRefreshTicks((prev) => {
                const next = { ...prev };
                for (const id of targets) {
                    next[id] = (prev[id] ?? 0) + 1;
                }
                return next;
            });
            setEvents((prev) => {
                const next: RuntimeVariableEvent = {
                    id: prev.length > 0 ? prev[0].id + 1 : 1,
                    at: new Date().toISOString(),
                    kind: 'refresh',
                    key: 'trigger-refresh',
                    value: targets.join(','),
                    source: source?.trim() || undefined,
                };
                return [next, ...prev].slice(0, 100);
            });
        },
        setTimersPaused: (paused: boolean, source?: string) => {
            const nextPaused = Boolean(paused);
            setTimersPausedState(nextPaused);
            setEvents((prev) => {
                const next: RuntimeVariableEvent = {
                    id: prev.length > 0 ? prev[0].id + 1 : 1,
                    at: new Date().toISOString(),
                    kind: 'timer',
                    key: 'timersPaused',
                    value: nextPaused ? 'paused' : 'running',
                    source: source?.trim() || undefined,
                };
                return [next, ...prev].slice(0, 100);
            });
        },
        toggleTimersPaused: (source?: string) => {
            setTimersPausedState((prevPaused) => {
                const nextPaused = !prevPaused;
                setEvents((prev) => {
                    const next: RuntimeVariableEvent = {
                        id: prev.length > 0 ? prev[0].id + 1 : 1,
                        at: new Date().toISOString(),
                        kind: 'timer',
                        key: 'timersPaused',
                        value: nextPaused ? 'paused' : 'running',
                        source: source?.trim() || undefined,
                    };
                    return [next, ...prev].slice(0, 100);
                });
                return nextPaused;
            });
        },
        openPanel: (title: string, body: string, source?: string) => {
            setPanel({
                open: true,
                title: String(title || '').trim() || '详情',
                body: String(body || '').trim(),
                source: source?.trim() || undefined,
            });
        },
        closePanel: () => {
            setPanel(emptyPanel);
        },
    }), [
        activePageId,
        drillView,
        hiddenComponentIds,
        highlightedItem,
        normalizedDefinitions,
        orgShortNameMap,
        panel,
        refreshTicks,
        runtimeMeta,
        timersPaused,
        values,
        visibilityOverrides,
    ]); // events removed from deps

    return (
        <ScreenRuntimeContext.Provider value={contextValue}>
            {children}
            {drillView.depth > 0 ? (
                <nav className="screen-runtime__drill-view-nav" aria-label="内部视图导航">
                    <button type="button" onClick={drillView.navigateToRoot}>全部</button>
                    {drillView.breadcrumbs.map((entry, index) => {
                        const isLast = index === drillView.breadcrumbs.length - 1;
                        return (
                            <span key={`${entry.viewId}-${index}`}>
                                <span aria-hidden="true">/</span>
                                {isLast ? (
                                    <strong>{entry.label}</strong>
                                ) : (
                                    <button type="button" onClick={() => drillView.navigateToLevel(index + 1)}>
                                        {entry.label}
                                    </button>
                                )}
                            </span>
                        );
                    })}
                    <button
                        type="button"
                        onClick={() => drillView.navigateToLevel(Math.max(0, drillView.depth - 1))}
                    >
                        返回上一层
                    </button>
                    <button type="button" onClick={drillView.navigateToRoot}>重置</button>
                </nav>
            ) : null}
        </ScreenRuntimeContext.Provider>
    );
}

export function useScreenRuntime() {
    return useContext(ScreenRuntimeContext);
}

export function RuntimeTimerControl({ isDark = false }: { isDark?: boolean }) {
    const { timersPaused, toggleTimersPaused } = useScreenRuntime();
    return (
        <div className="flex items-center justify-between gap-2">
            <span
                className="text-xs"
                style={{ color: isDark ? 'rgba(226, 232, 240, 0.85)' : '#334155' }}
            >
                {timersPaused ? '定时触发已暂停' : '定时触发运行中'}
            </span>
            <button
                type="button"
                data-testid="runtime-timer-toggle"
                onClick={() => toggleTimersPaused('runtime-control')}
                className="px-2.5 py-1 rounded-md text-xs font-medium cursor-pointer border"
                style={{
                    borderColor: isDark ? 'rgba(148, 163, 184, 0.35)' : 'rgba(148, 163, 184, 0.5)',
                    background: timersPaused ? '#2563eb' : (isDark ? 'rgba(30, 41, 59, 0.9)' : '#ffffff'),
                    color: timersPaused ? '#ffffff' : (isDark ? '#e2e8f0' : '#0f172a'),
                }}
            >
                {timersPaused ? '恢复定时' : '暂停定时'}
            </button>
        </div>
    );
}
