import { createContext, useContext, useEffect, useMemo, useRef, useState, type CSSProperties, type ReactNode } from 'react';
import type { ScreenViewerScope } from '../../api/analyticsApi';
import type { ScreenGlobalVariable } from './types';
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

export type RuntimeEventKind = 'variable' | 'filter' | 'interaction' | 'drill-down' | 'drill-up' | 'jump' | 'action' | 'panel' | 'intent';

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
    getEvents: () => RuntimeVariableEvent[];
    setVariable: (key: string, value: string, source?: string) => void;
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
    getEvents: () => [],
    setVariable: () => {},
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

export function ScreenRuntimeProvider({
    definitions,
    runtimeMeta,
    orgShortNameMap: orgShortNameMapOverride,
    onDrillViewChange,
    children,
}: {
    definitions?: ScreenGlobalVariable[];
    runtimeMeta?: ScreenRuntimeMeta;
    orgShortNameMap?: OrgShortNameMap;
    onDrillViewChange?: (viewId: string | null) => void;
    children: ReactNode;
}) {
    const normalizedDefinitions = useMemo(() => normalizeDefinitions(definitions), [definitions]);
    const [values, setValues] = useState<Record<string, string>>({});
    const [events, setEvents] = useState<RuntimeVariableEvent[]>([]);
    const [loadedOrgShortNameMap, setLoadedOrgShortNameMap] = useState<OrgShortNameMap>(() =>
        orgShortNameMapOverride ?? getCachedOrgShortNameMap(),
    );
    const orgShortNameMap = orgShortNameMapOverride ?? loadedOrgShortNameMap;
    const rawDrillView = useDrillView();
    const drillValueSnapshotsRef = useRef<Record<string, string>[]>([]);
    const onDrillViewChangeRef = useRef(onDrillViewChange);
    const hasEnteredDrillViewRef = useRef(false);
    onDrillViewChangeRef.current = onDrillViewChange;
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
    }), [drillView, normalizedDefinitions, orgShortNameMap, panel, runtimeMeta, values]); // events removed from deps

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
