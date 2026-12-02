import { Plus, Trash2 } from 'lucide-react';
import type {
    ComponentInteractionConfig,
    ComponentInteractionMapping,
    ScreenActionConditionOperator,
    ScreenActionTrigger,
    ScreenComponent,
    ScreenComponentAction,
    ScreenGlobalVariable,
    ScreenPage,
    VisibilityActionMode,
} from '../../types';
import {
    ACTION_COMPONENT_TYPES,
    INTERACTION_COMPONENT_TYPES,
    getActionSourcePathCandidates,
} from './helpers';
import { ScreenJumpPicker } from './ScreenJumpPicker';

export function MappingEditor({
    keyPrefix,
    mappings,
    sourcePathCandidates,
    onChange,
}: {
    keyPrefix: string;
    mappings: ComponentInteractionMapping[];
    sourcePathCandidates: string[];
    onChange: (mappings: ComponentInteractionMapping[]) => void;
}) {
    const targetKeyCounts = new Map<string, number>();
    for (const mapping of mappings) {
        const targetKey = String(mapping.variableKey ?? '').trim();
        if (targetKey) targetKeyCounts.set(targetKey, (targetKeyCounts.get(targetKey) ?? 0) + 1);
    }
    const duplicateTargetKeys = new Set(
        Array.from(targetKeyCounts.entries())
            .filter(([, count]) => count > 1)
            .map(([targetKey]) => targetKey),
    );

    return (
        <>
            {mappings.length === 0 ? (
                <div role="alert" style={{ marginBottom: 6, color: '#f59e0b', fontSize: 11 }}>
                    至少添加一条字段映射
                </div>
            ) : null}
            {mappings.map((mapping, mappingIndex) => (
                <div
                    key={`${keyPrefix}-${mappingIndex}`}
                    className="border border-dashed border-border-default rounded-lg p-2 mb-2"
                >
                    <div className="property-row flex items-center mb-3">
                        <label className="property-label w-20 text-xs text-text-secondary">来源字段</label>
                        <input
                            list={`${keyPrefix}-source-path-${mappingIndex}`}
                            className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                            value={mapping.sourcePath || ''}
                            onChange={(e) => {
                                const next = [...mappings];
                                next[mappingIndex] = { ...next[mappingIndex], sourcePath: e.target.value };
                                onChange(next);
                            }}
                            placeholder="name / data.key / row[0]"
                        />
                        <datalist id={`${keyPrefix}-source-path-${mappingIndex}`}>
                            {sourcePathCandidates.map((item) => <option key={item} value={item} />)}
                        </datalist>
                    </div>
                    {!String(mapping.sourcePath ?? '').trim() ? (
                        <div role="alert" style={{ margin: '-6px 0 8px 80px', color: '#ef4444', fontSize: 11 }}>
                            来源字段不能为空
                        </div>
                    ) : null}
                    <div className="property-row flex items-center mb-3">
                        <label className="property-label w-20 text-xs text-text-secondary">目标参数</label>
                        <input
                            type="text"
                            className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                            value={mapping.variableKey || ''}
                            onChange={(e) => {
                                const next = [...mappings];
                                next[mappingIndex] = { ...next[mappingIndex], variableKey: e.target.value };
                                onChange(next);
                            }}
                            placeholder="selectedKey"
                        />
                    </div>
                    {!String(mapping.variableKey ?? '').trim() ? (
                        <div role="alert" style={{ margin: '-6px 0 8px 80px', color: '#ef4444', fontSize: 11 }}>
                            目标参数不能为空
                        </div>
                    ) : duplicateTargetKeys.has(String(mapping.variableKey ?? '').trim()) ? (
                        <div role="alert" style={{ margin: '-6px 0 8px 80px', color: '#ef4444', fontSize: 11 }}>
                            目标参数不能重复
                        </div>
                    ) : null}
                    <div className="property-row flex items-center mb-3">
                        <label className="property-label w-20 text-xs text-text-secondary">值转换</label>
                        <select
                            className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                            value={String(mapping.transform || 'raw')}
                            onChange={(e) => {
                                const next = [...mappings];
                                next[mappingIndex] = {
                                    ...next[mappingIndex],
                                    transform: e.target.value as ComponentInteractionMapping['transform'],
                                };
                                onChange(next);
                            }}
                        >
                            <option value="raw">原值</option>
                            <option value="string">字符串</option>
                            <option value="number">数值</option>
                            <option value="lowercase">转小写</option>
                            <option value="uppercase">转大写</option>
                        </select>
                    </div>
                    <button
                        type="button"
                        className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                        onClick={() => onChange(mappings.filter((_, index) => index !== mappingIndex))}
                        style={{ width: '100%', textAlign: 'center', cursor: 'pointer', color: '#ef4444', display: 'inline-flex', alignItems: 'center', justifyContent: 'center', gap: 6 }}
                    >
                        <Trash2 size={13} aria-hidden="true" />
                        删除映射
                    </button>
                </div>
            ))}
            <button
                type="button"
                className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                onClick={() => onChange([
                    ...mappings,
                    { variableKey: '', sourcePath: 'name', transform: 'raw', fallbackValue: '' },
                ])}
                style={{ width: '100%', textAlign: 'center', cursor: 'pointer', color: '#2563eb', display: 'inline-flex', alignItems: 'center', justifyContent: 'center', gap: 6 }}
            >
                <Plus size={13} aria-hidden="true" />
                添加字段映射
            </button>
        </>
    );
}

export function renderInteractionConfig(
    component: ScreenComponent,
    globalVariables: ScreenGlobalVariable[],
    updateComponent: (id: string, updates: Partial<ScreenComponent>) => void,
    options?: { embedded?: boolean },
) {
    if (!INTERACTION_COMPONENT_TYPES.has(component.type)) {
        return null;
    }

    const defaultInteraction: ComponentInteractionConfig = {
        enabled: false,
        mappings: [],
        jumpEnabled: false,
        jumpUrlTemplate: '',
        jumpOpenMode: 'new-tab',
    };
    const interaction: ComponentInteractionConfig = component.interaction ?? defaultInteraction;
    const mappings = interaction.mappings ?? [];
    const sourcePathCandidates = (() => {
        const t = component.type;
        if (t === 'pie-chart' || t === 'funnel-chart') return ['name', 'value', 'percent', 'data.name'];
        if (t === 'map-chart') return ['name', 'data.name', 'data.value', 'value'];
        if (t === 'table' || t === 'scroll-board') return ['row[0]', 'row[1]', 'row[2]', 'name', 'value'];
        if (t === 'scatter-chart') return ['name', 'value', 'data[0]', 'data[1]', 'seriesName'];
        if (t === 'treemap-chart' || t === 'sunburst-chart') return ['name', 'value', 'data.name', 'treePathInfo'];
        if (t === 'radar-chart') return ['name', 'seriesName', 'value', 'data.name'];
        return ['name', 'seriesName', 'value', 'data.name', 'data.value', 'data.code'];
    })();

    const setInteraction = (next: ComponentInteractionConfig) => {
        updateComponent(component.id, { interaction: next });
    };

    const updateMapping = (index: number, patch: Partial<ComponentInteractionMapping>) => {
        const next = [...mappings];
        next[index] = { ...next[index], ...patch };
        setInteraction({ ...interaction, mappings: next });
    };

    const content = (
        <>
            <div className="property-row flex items-center mb-3">
                <label className="property-label w-20 text-xs text-text-secondary">启用点击联动</label>
                <input
                    type="checkbox"
                    checked={interaction.enabled ?? false}
                    onChange={(e) => setInteraction({ ...interaction, enabled: e.target.checked })}
                />
            </div>

            {interaction.enabled && (
                <>
                    {globalVariables.length === 0 && (
                        <div style={{ fontSize: 13, color: 'var(--color-text-secondary)', marginBottom: 8 }}>
                            请先在顶部“变量”里创建全局变量。
                        </div>
                    )}

                    {mappings.map((mapping, index) => (
                        <div
                            key={`interaction-${index}`}
                            style={{
                                border: '1px solid rgba(255,255,255,0.06)',
                                borderRadius: 4,
                                padding: 8,
                                marginBottom: 8,
                            }}
                        >
                            <div className="property-row flex items-center mb-3">
                                <label className="property-label w-20 text-xs text-text-secondary">目标变量</label>
                                <select
                                    className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                    value={mapping.variableKey || ''}
                                    onChange={(e) => updateMapping(index, { variableKey: e.target.value })}
                                >
                                    <option value="">-- 请选择 --</option>
                                    {globalVariables.map((item) => (
                                        <option key={item.key} value={item.key}>
                                            {item.label || item.key} ({item.key})
                                        </option>
                                    ))}
                                </select>
                            </div>

                            <div className="property-row flex items-center mb-3">
                                <label className="property-label w-20 text-xs text-text-secondary">取值路径</label>
                                <input
                                    list={`interaction-source-path-${index}`}
                                    className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                    value={mapping.sourcePath || 'name'}
                                    onChange={(e) => updateMapping(index, { sourcePath: e.target.value })}
                                    placeholder="name / data.name / value"
                                />
                                <datalist id={`interaction-source-path-${index}`}>
                                    {sourcePathCandidates.map((item) => (
                                        <option key={item} value={item} />
                                    ))}
                                </datalist>
                            </div>

                            <div className="property-row flex items-center mb-3">
                                <label className="property-label w-20 text-xs text-text-secondary">值转换</label>
                                <select
                                    className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                    value={String(mapping.transform || 'raw')}
                                    onChange={(e) => updateMapping(index, { transform: e.target.value as ComponentInteractionMapping['transform'] })}
                                >
                                    <option value="raw">原值</option>
                                    <option value="string">字符串</option>
                                    <option value="number">数值</option>
                                    <option value="lowercase">转小写</option>
                                    <option value="uppercase">转大写</option>
                                </select>
                            </div>

                            <div className="property-row flex items-center mb-3">
                                <label className="property-label w-20 text-xs text-text-secondary">默认值</label>
                                <input
                                    className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                    value={mapping.fallbackValue || ''}
                                    onChange={(e) => updateMapping(index, { fallbackValue: e.target.value })}
                                    placeholder="取值为空时写入该值"
                                />
                            </div>

                            <button
                                type="button"
                                className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                onClick={() => setInteraction({ ...interaction, mappings: mappings.filter((_, i) => i !== index) })}
                                style={{ width: '100%', cursor: 'pointer', textAlign: 'center', color: '#ef4444', display: 'inline-flex', alignItems: 'center', justifyContent: 'center', gap: 6 }}
                            >
                                <Trash2 size={13} aria-hidden="true" />
                                删除联动规则
                            </button>
                        </div>
                    ))}

                    <button
                        type="button"
                        className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                        onClick={() => setInteraction({
                            ...interaction,
                            mappings: [...mappings, {
                                variableKey: globalVariables[0]?.key ?? '',
                                sourcePath: 'name',
                                transform: 'raw',
                                fallbackValue: '',
                            }],
                        })}
                        style={{ width: '100%', cursor: 'pointer', textAlign: 'center', color: '#6366f1', display: 'inline-flex', alignItems: 'center', justifyContent: 'center', gap: 6 }}
                    >
                        <Plus size={13} aria-hidden="true" />
                        添加联动规则
                    </button>
                    <div style={{ fontSize: 13, color: 'var(--color-text-secondary)', marginTop: 6, lineHeight: 1.5 }}>
                        支持自定义路径，例如 <code>data.code</code>；可对值做数值/大小写转换，并设置空值回退。
                    </div>

                    <div className="property-row flex items-center mb-3" style={{ marginTop: 10 }}>
                        <label className="property-label w-20 text-xs text-text-secondary">启用点击跳转</label>
                        <input
                            type="checkbox"
                            checked={interaction.jumpEnabled === true}
                            onChange={(e) => setInteraction({ ...interaction, jumpEnabled: e.target.checked })}
                        />
                    </div>

                    {interaction.jumpEnabled === true && (
                        <>
                            <div className="property-row flex items-center mb-3">
                                <label className="property-label w-20 text-xs text-text-secondary">跳转链接模板</label>
                                <input
                                    className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                    value={interaction.jumpUrlTemplate || ''}
                                    onChange={(e) => setInteraction({ ...interaction, jumpUrlTemplate: e.target.value })}
                                    placeholder="https://host/path?name={{name}}&value={{value}}"
                                />
                            </div>
                            <div className="property-row flex items-center mb-3">
                                <label className="property-label w-20 text-xs text-text-secondary">打开方式</label>
                                <select
                                    className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                    value={interaction.jumpOpenMode || 'new-tab'}
                                    onChange={(e) => setInteraction({
                                        ...interaction,
                                        jumpOpenMode: e.target.value === 'self' ? 'self' : 'new-tab',
                                    })}
                                >
                                    <option value="new-tab">新窗口</option>
                                    <option value="self">当前窗口</option>
                                </select>
                            </div>
                            <div style={{ fontSize: 13, color: 'var(--color-text-secondary)', marginTop: 4 }}>
                                支持占位符: {'{{name}} / {{seriesName}} / {{value}} / {{data.name}}'}
                            </div>
                        </>
                    )}
                </>
            )}
        </>
    );

    if (options?.embedded) {
        return content;
    }
    return (
        <div className="property-section py-3 border-b border-border-default">
            <div className="property-section-title text-xs font-semibold text-text-secondary uppercase tracking-wide mb-2">联动配置</div>
            {content}
        </div>
    );
}

function TargetComponentsPicker({
    selectedIds,
    components,
    currentComponentId,
    emptyHint,
    onChange,
}: {
    selectedIds: string[];
    components: ScreenComponent[];
    currentComponentId: string;
    emptyHint: string;
    onChange: (nextIds: string[]) => void;
}) {
    const toggleId = (id: string) => {
        if (selectedIds.includes(id)) {
            onChange(selectedIds.filter((item) => item !== id));
        } else {
            onChange([...selectedIds, id]);
        }
    };

    return (
        <div className="mb-3">
            <div className="property-row flex items-center mb-1.5">
                <label className="property-label w-20 text-xs text-text-secondary">目标组件</label>
                <input
                    type="text"
                    className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                    value={selectedIds.join(',')}
                    onChange={(e) => {
                        const parsed = e.target.value
                            .split(',')
                            .map((item) => item.trim())
                            .filter(Boolean);
                        onChange(Array.from(new Set(parsed)));
                    }}
                    placeholder={emptyHint}
                />
            </div>
            {components.length > 0 ? (
                <div
                    className="max-h-28 overflow-y-auto rounded border border-border-default bg-surface-card p-1.5 space-y-1"
                    style={{ marginLeft: 80 }}
                >
                    {components.map((item) => {
                        const checked = selectedIds.includes(item.id);
                        return (
                            <label
                                key={item.id}
                                className="flex items-center gap-1.5 text-xs text-text-primary cursor-pointer select-none"
                            >
                                <input
                                    type="checkbox"
                                    checked={checked}
                                    onChange={() => toggleId(item.id)}
                                />
                                <span className="truncate">
                                    {item.name || item.id}
                                    {item.id === currentComponentId ? ' (当前组件)' : ''}
                                </span>
                            </label>
                        );
                    })}
                </div>
            ) : null}
        </div>
    );
}

export function renderActionConfig(
    component: ScreenComponent,
    updateComponent: (id: string, updates: Partial<ScreenComponent>) => void,
    pages: ScreenPage[] = [],
    options?: { embedded?: boolean; components?: ScreenComponent[] },
) {
    if (!ACTION_COMPONENT_TYPES.has(component.type)) {
        return null;
    }

    const actions: ScreenComponentAction[] = component.actions ?? [];
    const sourcePathCandidates = getActionSourcePathCandidates(component.type);
    const availableComponents = options?.components ?? [];

    const setActions = (next: ScreenComponentAction[]) => {
        updateComponent(component.id, { actions: next });
    };

    const updateAction = (index: number, patch: Partial<ScreenComponentAction>) => {
        const next = [...actions];
        next[index] = { ...next[index], ...patch };
        setActions(next);
    };

    const updateMappings = (index: number, nextMappings: ComponentInteractionMapping[]) => {
        updateAction(index, { mappings: nextMappings });
    };

    const content = (
        <>
            {actions.length === 0 ? (
                <div style={{ fontSize: 13, color: 'var(--color-text-secondary)', marginBottom: 8 }}>
                    当前组件还没有动作入口。支持点击、悬停和定时轮询触发，可配置变量联动、高亮/选中、组件显隐、切页、刷新及跳转。
                </div>
            ) : null}

            {actions.map((action, index) => {
                const actionType = action.type || 'set-variable';
                const actionTrigger: ScreenActionTrigger = action.trigger === 'hover' || action.trigger === 'timer'
                    ? action.trigger
                    : 'click';
                const mappings = action.mappings ?? [];
                const targetIds = Array.isArray(action.targetComponentIds) ? action.targetComponentIds : [];
                const showMappings = actionType === 'set-variable'
                    || actionType === 'jump-url'
                    || actionType === 'open-url'
                    || actionType === 'drill-view'
                    || actionType === 'emit-intent';
                return (
                    <div
                        key={`action-${index}`}
                        className="border border-border-default rounded-[10px] p-2.5 mb-2.5 bg-surface-muted/40"
                    >
                        <div className="property-row flex items-center mb-3">
                            <label className="property-label w-20 text-xs text-text-secondary">动作标题</label>
                            <input
                                type="text"
                                className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                value={action.label || ''}
                                onChange={(e) => updateAction(index, { label: e.target.value })}
                                placeholder="查看 / 联动高亮 / 定时刷新"
                            />
                        </div>

                        <div className="property-row flex items-center mb-3">
                            <label className="property-label w-20 text-xs text-text-secondary">触发事件</label>
                            <select
                                className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                value={actionTrigger}
                                onChange={(e) => {
                                    const nextTrigger = e.target.value as ScreenActionTrigger;
                                    updateAction(index, {
                                        trigger: nextTrigger,
                                        ...(nextTrigger === 'timer' && !(Number(action.intervalSeconds) >= 1)
                                            ? { intervalSeconds: 30 }
                                            : {}),
                                    });
                                }}
                            >
                                <option value="click">点击 (click)</option>
                                <option value="hover">悬停 (hover)</option>
                                <option value="timer">定时轮询 (timer)</option>
                            </select>
                        </div>

                        {actionTrigger === 'timer' ? (
                            <div className="mb-3">
                                <div className="property-row flex items-center">
                                    <label className="property-label w-20 text-xs text-text-secondary">轮询间隔(秒)</label>
                                    <input
                                        type="number"
                                        min={1}
                                        max={3600}
                                        step={1}
                                        className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                        value={action.intervalSeconds ?? 30}
                                        onChange={(e) => {
                                            const raw = Number(e.target.value);
                                            updateAction(index, {
                                                intervalSeconds: Number.isFinite(raw)
                                                    ? Math.min(3600, Math.max(1, Math.floor(raw)))
                                                    : 30,
                                            });
                                        }}
                                    />
                                </div>
                                <div style={{ fontSize: 11, color: 'var(--color-text-secondary)', marginTop: 4, marginLeft: 80 }}>
                                    范围 1~3600 秒，仅在预览/运行态生效（设计态自动暂停，运行态支持暂停/恢复）。
                                </div>
                            </div>
                        ) : null}

                        <div className="mb-3 border border-dashed border-border-default rounded-lg p-2">
                            <label className="flex items-center gap-1.5 text-xs text-text-secondary cursor-pointer mb-1.5">
                                <input
                                    type="checkbox"
                                    checked={Boolean(action.triggerCondition)}
                                    onChange={(e) =>
                                        updateAction(index, {
                                            triggerCondition: e.target.checked
                                                ? { field: sourcePathCandidates[0] || 'name', operator: 'eq', value: '' }
                                                : undefined,
                                        })
                                    }
                                />
                                启用条件触发
                            </label>
                            {action.triggerCondition ? (
                                <div className="space-y-2 mt-1.5">
                                    <div className="property-row flex items-center">
                                        <label className="property-label w-16 text-xs text-text-secondary">条件字段</label>
                                        <input
                                            list={`action-cond-field-${index}`}
                                            className="property-input flex-1 px-2 py-1 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                            value={action.triggerCondition.field || ''}
                                            onChange={(e) =>
                                                updateAction(index, {
                                                    triggerCondition: {
                                                        ...action.triggerCondition!,
                                                        field: e.target.value,
                                                    },
                                                })
                                            }
                                            placeholder="name / value / data.status"
                                        />
                                        <datalist id={`action-cond-field-${index}`}>
                                            {sourcePathCandidates.map((item) => (
                                                <option key={item} value={item} />
                                            ))}
                                        </datalist>
                                    </div>
                                    <div className="property-row flex items-center">
                                        <label className="property-label w-16 text-xs text-text-secondary">条件运算</label>
                                        <select
                                            className="property-input flex-1 px-2 py-1 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                            value={action.triggerCondition.operator || 'eq'}
                                            onChange={(e) =>
                                                updateAction(index, {
                                                    triggerCondition: {
                                                        ...action.triggerCondition!,
                                                        operator: e.target.value as ScreenActionConditionOperator,
                                                    },
                                                })
                                            }
                                        >
                                            <option value="eq">等于 (eq)</option>
                                            <option value="ne">不等于 (ne)</option>
                                            <option value="gt">大于 (gt)</option>
                                            <option value="lt">小于 (lt)</option>
                                            <option value="contains">包含 (contains)</option>
                                            <option value="in">属于列表 (in)</option>
                                        </select>
                                    </div>
                                    <div className="property-row flex items-center">
                                        <label className="property-label w-16 text-xs text-text-secondary">条件值</label>
                                        <input
                                            type="text"
                                            className="property-input flex-1 px-2 py-1 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                            value={action.triggerCondition.value || ''}
                                            onChange={(e) =>
                                                updateAction(index, {
                                                    triggerCondition: {
                                                        ...action.triggerCondition!,
                                                        value: e.target.value,
                                                    },
                                                })
                                            }
                                            placeholder={
                                                action.triggerCondition.operator === 'in'
                                                    ? '多个值用逗号分隔，如 A,B,C'
                                                    : '匹配值'
                                            }
                                        />
                                    </div>
                                </div>
                            ) : null}
                        </div>

                        <div className="property-row flex items-center mb-3">
                            <label className="property-label w-20 text-xs text-text-secondary">动作类型</label>
                            <select
                                className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                value={actionType}
                                onChange={(e) => updateAction(index, { type: e.target.value as ScreenComponentAction['type'] })}
                            >
                                <option value="set-variable">写入变量</option>
                                <option value="highlight">高亮联动 (highlight)</option>
                                <option value="select">选中联动 (select)</option>
                                <option value="toggle-visibility">显隐控制 (toggle-visibility)</option>
                                <option value="switch-page">切换页面 (switch-page)</option>
                                <option value="trigger-refresh">触发刷新 (trigger-refresh)</option>
                                <option value="open-url">打开链接 (open-url)</option>
                                <option value="jump-url">页面跳转</option>
                                <option value="drill-down">下钻</option>
                                <option value="drill-up">上卷返回</option>
                                <option value="drill-view">切换内部视图</option>
                                <option value="open-panel">打开详情面板</option>
                                <option value="emit-intent">发出意图事件</option>
                            </select>
                        </div>

                        {showMappings ? (
                            <MappingEditor
                                keyPrefix={`action-${index}`}
                                mappings={mappings}
                                sourcePathCandidates={sourcePathCandidates}
                                onChange={(next) => updateMappings(index, next)}
                            />
                        ) : null}

                        {(actionType === 'highlight' || actionType === 'select') ? (
                            <>
                                <div className="property-row flex items-center mb-3">
                                    <label className="property-label w-20 text-xs text-text-secondary">匹配字段</label>
                                    <input
                                        list={`action-highlight-path-${index}`}
                                        className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                        value={action.highlightSourcePath || 'name'}
                                        onChange={(e) => updateAction(index, { highlightSourcePath: e.target.value })}
                                        placeholder="name / seriesName / row[0]"
                                    />
                                    <datalist id={`action-highlight-path-${index}`}>
                                        {sourcePathCandidates.map((item) => <option key={item} value={item} />)}
                                    </datalist>
                                </div>
                                <TargetComponentsPicker
                                    selectedIds={targetIds}
                                    components={availableComponents}
                                    currentComponentId={component.id}
                                    emptyHint="留空表示广播至当前页所有组件"
                                    onChange={(nextIds) => updateAction(index, { targetComponentIds: nextIds })}
                                />
                            </>
                        ) : null}

                        {actionType === 'toggle-visibility' ? (
                            <>
                                <div className="property-row flex items-center mb-3">
                                    <label className="property-label w-20 text-xs text-text-secondary">显隐模式</label>
                                    <select
                                        className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                        value={action.visibilityMode || 'toggle'}
                                        onChange={(e) => updateAction(index, { visibilityMode: e.target.value as VisibilityActionMode })}
                                    >
                                        <option value="toggle">切换显示/隐藏 (toggle)</option>
                                        <option value="show">显示 (show)</option>
                                        <option value="hide">隐藏 (hide)</option>
                                    </select>
                                </div>
                                <TargetComponentsPicker
                                    selectedIds={targetIds}
                                    components={availableComponents}
                                    currentComponentId={component.id}
                                    emptyHint="选择或输入目标组件 ID（逗号分隔）"
                                    onChange={(nextIds) => updateAction(index, { targetComponentIds: nextIds })}
                                />
                            </>
                        ) : null}

                        {actionType === 'switch-page' ? (
                            <div className="property-row flex items-center mb-3">
                                <label className="property-label w-20 text-xs text-text-secondary">目标页面</label>
                                {pages.length > 0 ? (
                                    <select
                                        className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                        value={action.targetPageId || ''}
                                        onChange={(e) => updateAction(index, { targetPageId: e.target.value })}
                                    >
                                        <option value="">-- 请选择目标页面 --</option>
                                        {pages.map((page) => (
                                            <option key={page.id} value={page.id}>{page.name || page.id}</option>
                                        ))}
                                    </select>
                                ) : (
                                    <input
                                        type="text"
                                        className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                        value={action.targetPageId || ''}
                                        onChange={(e) => updateAction(index, { targetPageId: e.target.value })}
                                        placeholder="输入目标页面 ID"
                                    />
                                )}
                            </div>
                        ) : null}

                        {actionType === 'trigger-refresh' ? (
                            <TargetComponentsPicker
                                selectedIds={targetIds}
                                components={availableComponents}
                                currentComponentId={component.id}
                                emptyHint="留空表示刷新当前组件"
                                onChange={(nextIds) => updateAction(index, { targetComponentIds: nextIds })}
                            />
                        ) : null}

                        {actionType === 'drill-view' ? (
                            <>
                                <div className="property-row flex items-center mb-3">
                                    <label className="property-label w-20 text-xs text-text-secondary">目标视图 ID</label>
                                    <select
                                        className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                        value={action.drillViewId || ''}
                                        onChange={(e) => updateAction(index, { drillViewId: e.target.value })}
                                    >
                                        <option value="">-- 请选择当前大屏页面 --</option>
                                        {pages.map((page) => (
                                            <option key={page.id} value={page.id}>{page.name || page.id}</option>
                                        ))}
                                    </select>
                                </div>
                                <div className="property-row flex items-center mb-3">
                                    <label className="property-label w-20 text-xs text-text-secondary">导航标签</label>
                                    <input
                                        type="text"
                                        className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                        value={action.drillViewLabel || ''}
                                        onChange={(e) => updateAction(index, { drillViewLabel: e.target.value })}
                                        placeholder="明细"
                                    />
                                </div>
                            </>
                        ) : null}

                        {(actionType === 'jump-url' || actionType === 'open-url') ? (
                            <>
                                <ScreenJumpPicker
                                    value={action.jumpUrlTemplate || ''}
                                    onChange={(url) => updateAction(index, { jumpUrlTemplate: url })}
                                />
                                <div className="property-row flex items-center mb-3">
                                    <label className="property-label w-20 text-xs text-text-secondary">打开方式</label>
                                    <select
                                        className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                        value={action.jumpOpenMode || 'new-tab'}
                                        onChange={(e) => updateAction(index, { jumpOpenMode: e.target.value === 'self' ? 'self' : 'new-tab' })}
                                    >
                                        <option value="new-tab">新窗口</option>
                                        <option value="self">当前窗口</option>
                                    </select>
                                </div>
                            </>
                        ) : null}

                        {actionType === 'open-panel' ? (
                            <>
                                <div className="property-row flex items-center mb-3">
                                    <label className="property-label w-20 text-xs text-text-secondary">面板标题模板</label>
                                    <input
                                        type="text"
                                        className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                        value={action.panelTitle || ''}
                                        onChange={(e) => updateAction(index, { panelTitle: e.target.value })}
                                        placeholder="{{name}} 明细"
                                    />
                                </div>
                                <div className="property-row flex items-center mb-3">
                                    <label className="property-label w-20 text-xs text-text-secondary">面板内容模板</label>
                                    <textarea
                                        className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                        rows={4}
                                        value={action.panelBodyTemplate || ''}
                                        onChange={(e) => updateAction(index, { panelBodyTemplate: e.target.value })}
                                        placeholder={'负责人：{{责任人}}\n状态：{{状态}}\n建议：发起协调'}
                                    />
                                </div>
                            </>
                        ) : null}

                        {actionType === 'emit-intent' ? (
                            <>
                                <div className="property-row flex items-center mb-3">
                                    <label className="property-label w-20 text-xs text-text-secondary">意图名称</label>
                                    <input
                                        type="text"
                                        className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                        value={action.intentName || ''}
                                        onChange={(e) => updateAction(index, { intentName: e.target.value })}
                                        placeholder="project.follow-up"
                                    />
                                </div>
                                <div className="property-row flex items-center mb-3">
                                    <label className="property-label w-20 text-xs text-text-secondary">意图负载模板</label>
                                    <textarea
                                        className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                        rows={4}
                                        value={action.intentPayloadTemplate || ''}
                                        onChange={(e) => updateAction(index, { intentPayloadTemplate: e.target.value })}
                                        placeholder={'{"project":"{{name}}","owner":"{{责任人}}"}'}
                                    />
                                </div>
                            </>
                        ) : null}

                        {(actionType === 'drill-down' || actionType === 'drill-up') ? (
                            <div style={{ fontSize: 13, color: 'var(--color-text-secondary)', marginTop: 6 }}>
                                {actionType === 'drill-down'
                                    ? '运行态会复用当前组件的下钻链路，并使用点击值推进到下一层。'
                                    : '运行态会从当前钻取层级返回上一层。'}
                            </div>
                        ) : null}

                        <button
                            type="button"
                            className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                            onClick={() => setActions(actions.filter((_, i) => i !== index))}
                            style={{ width: '100%', textAlign: 'center', cursor: 'pointer', color: '#ef4444', marginTop: 8, display: 'inline-flex', alignItems: 'center', justifyContent: 'center', gap: 6 }}
                        >
                            <Trash2 size={13} aria-hidden="true" />
                            删除动作
                        </button>
                    </div>
                );
            })}

            <button
                type="button"
                className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                onClick={() => setActions([
                    ...actions,
                    { type: 'open-panel', label: '查看', panelTitle: '{{name}}', panelBodyTemplate: '{{name}}' },
                ])}
                style={{ width: '100%', textAlign: 'center', cursor: 'pointer', color: '#2563eb', display: 'inline-flex', alignItems: 'center', justifyContent: 'center', gap: 6 }}
            >
                <Plus size={13} aria-hidden="true" />
                添加动作入口
            </button>
        </>
    );

    if (options?.embedded) {
        return content;
    }
    return (
        <div className="property-section py-3 border-b border-border-default">
            <div className="property-section-title text-xs font-semibold text-text-secondary uppercase tracking-wide mb-2">动作入口</div>
            {content}
        </div>
    );
}
