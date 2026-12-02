import { ArrowDown, ArrowUp, Plus, Trash2 } from 'lucide-react';
import type {
    DataTransformComputeOp,
    DataTransformConfig,
    DataTransformFilterOp,
    DataTransformStep,
    ScreenComponent,
} from '../../types';
import { SectionToggle } from './SectionToggle';

interface DataTransformSectionOptions {
    selectedComponent: ScreenComponent;
    handleConfigChange: (key: string, value: unknown) => void;
    isSectionCollapsed: (sectionKey: string) => boolean;
    toggleSection: (sectionKey: string) => void;
}

const STEP_KIND_LABELS: Record<DataTransformStep['kind'], string> = {
    fieldMap: '字段映射',
    filter: '条件过滤',
    sort: '排序',
    limit: '截断前 N 行',
    compute: '算术计算列',
    'map-values': '枚举值替换',
};

function createDefaultStep(kind: DataTransformStep['kind'], firstCol: string): DataTransformStep {
    const id = `step_${Date.now()}_${Math.random().toString(36).slice(2, 6)}`;
    if (kind === 'fieldMap') {
        return { id, kind: 'fieldMap', pickOnly: false, mappings: [{ source: firstCol, target: firstCol }] };
    }
    if (kind === 'filter') {
        return { id, kind: 'filter', field: firstCol, operator: 'equals', value: '' };
    }
    if (kind === 'sort') {
        return { id, kind: 'sort', field: firstCol, order: 'desc' };
    }
    if (kind === 'limit') {
        return { id, kind: 'limit', count: 10 };
    }
    if (kind === 'map-values') {
        return { id, kind: 'map-values', field: firstCol, mappings: {}, defaultValue: undefined };
    }
    return {
        id,
        kind: 'compute',
        leftField: firstCol,
        operator: 'add',
        rightMode: 'constant',
        rightConstant: 0,
        outputField: 'computed_value',
    };
}

export function renderDataTransformConfig({
    selectedComponent,
    handleConfigChange,
    isSectionCollapsed,
    toggleSection,
}: DataTransformSectionOptions) {
    const isCollapsed = isSectionCollapsed('data-transform');
    const sourceColumns = (
        selectedComponent.config._sourceColumns as Array<{ name: string; displayName?: string }> | undefined
    ) ?? [];
    const columnNames = sourceColumns.map((col) => col.name).filter(Boolean);
    const firstCol = columnNames[0] ?? '';

    const rawConfig = selectedComponent.config._dataTransform as DataTransformConfig | undefined;
    const transform: DataTransformConfig = {
        enabled: rawConfig?.enabled === true,
        steps: Array.isArray(rawConfig?.steps) ? rawConfig.steps : [],
    };

    const setTransform = (next: DataTransformConfig) => {
        handleConfigChange('_dataTransform', next);
    };

    const updateStep = (index: number, nextStep: DataTransformStep) => {
        const nextSteps = [...transform.steps];
        nextSteps[index] = nextStep;
        setTransform({ ...transform, steps: nextSteps });
    };

    const removeStep = (index: number) => {
        setTransform({ ...transform, steps: transform.steps.filter((_, i) => i !== index) });
    };

    const moveStep = (index: number, delta: -1 | 1) => {
        const target = index + delta;
        if (target < 0 || target >= transform.steps.length) return;
        const nextSteps = [...transform.steps];
        const tmp = nextSteps[index];
        nextSteps[index] = nextSteps[target];
        nextSteps[target] = tmp;
        setTransform({ ...transform, steps: nextSteps });
    };

    const addStep = (kind: DataTransformStep['kind']) => {
        setTransform({
            enabled: true,
            steps: [...transform.steps, createDefaultStep(kind, firstCol)],
        });
    };

    const datalistId = `data-transform-cols-${selectedComponent.id}`;

    return (
        <div className="property-section py-3 border-b border-border-default">
            <div className="property-section-title property-section-title-collapsible text-xs font-semibold text-text-secondary uppercase tracking-wide mb-2 flex items-center justify-between cursor-pointer select-none">
                <SectionToggle
                    collapsed={isCollapsed}
                    label="数据转换规则"
                    onToggle={() => toggleSection('data-transform')}
                />
                <label
                    style={{
                        fontSize: 13,
                        color: 'var(--color-text-secondary)',
                        display: 'flex',
                        alignItems: 'center',
                        gap: 4,
                        marginLeft: 'auto',
                    }}
                >
                    <input
                        type="checkbox"
                        checked={transform.enabled}
                        onChange={(e) => setTransform({ ...transform, enabled: e.target.checked })}
                    />
                    启用
                </label>
            </div>

            {!isCollapsed ? (
                <div>
                    <datalist id={datalistId}>
                        {columnNames.map((name) => (
                            <option key={name} value={name} />
                        ))}
                    </datalist>

                    {!transform.enabled ? (
                        <div style={{ fontSize: 12, color: 'var(--color-text-secondary)', marginBottom: 8 }}>
                            安全声明式数据转换管道（无脚本执行），支持字段映射、过滤、排序、截断、算术计算列和枚举值替换。
                        </div>
                    ) : null}

                    {transform.steps.map((step, index) => (
                        <div
                            key={step.id || `transform-step-${index}`}
                            className="border border-border-default rounded-[10px] p-2.5 mb-2.5 bg-surface-muted/40"
                        >
                            <div className="flex items-center justify-between gap-1 mb-2">
                                <span className="text-xs font-medium text-text-primary">
                                    #{index + 1} {STEP_KIND_LABELS[step.kind]}
                                </span>
                                <div className="flex items-center gap-1">
                                    <button
                                        type="button"
                                        disabled={index === 0}
                                        title="上移"
                                        onClick={() => moveStep(index, -1)}
                                        className="p-1 rounded border border-border-default bg-surface-card text-text-secondary disabled:opacity-40 cursor-pointer"
                                    >
                                        <ArrowUp size={12} aria-hidden="true" />
                                    </button>
                                    <button
                                        type="button"
                                        disabled={index === transform.steps.length - 1}
                                        title="下移"
                                        onClick={() => moveStep(index, 1)}
                                        className="p-1 rounded border border-border-default bg-surface-card text-text-secondary disabled:opacity-40 cursor-pointer"
                                    >
                                        <ArrowDown size={12} aria-hidden="true" />
                                    </button>
                                    <button
                                        type="button"
                                        title="删除步骤"
                                        onClick={() => removeStep(index)}
                                        className="p-1 rounded border border-border-default bg-surface-card cursor-pointer"
                                        style={{ color: '#ef4444' }}
                                    >
                                        <Trash2 size={12} aria-hidden="true" />
                                    </button>
                                </div>
                            </div>

                            {step.kind === 'fieldMap' ? (
                                <div className="space-y-2">
                                    <label className="flex items-center gap-1.5 text-xs text-text-secondary cursor-pointer">
                                        <input
                                            type="checkbox"
                                            checked={step.pickOnly === true}
                                            onChange={(e) => updateStep(index, { ...step, pickOnly: e.target.checked })}
                                        />
                                        仅保留以下映射字段
                                    </label>
                                    {step.mappings.map((pair, pairIndex) => (
                                        <div key={pairIndex} className="flex items-center gap-1.5">
                                            <input
                                                list={datalistId}
                                                className="property-input flex-1 min-w-0 px-2 py-1 border border-border-default rounded bg-surface-card text-text-primary text-xs"
                                                value={pair.source}
                                                placeholder="原字段"
                                                onChange={(e) => {
                                                    const nextMappings = [...step.mappings];
                                                    nextMappings[pairIndex] = { ...pair, source: e.target.value };
                                                    updateStep(index, { ...step, mappings: nextMappings });
                                                }}
                                            />
                                            <span className="text-xs text-text-secondary">→</span>
                                            <input
                                                className="property-input flex-1 min-w-0 px-2 py-1 border border-border-default rounded bg-surface-card text-text-primary text-xs"
                                                value={pair.target}
                                                placeholder="新字段名"
                                                onChange={(e) => {
                                                    const nextMappings = [...step.mappings];
                                                    nextMappings[pairIndex] = { ...pair, target: e.target.value };
                                                    updateStep(index, { ...step, mappings: nextMappings });
                                                }}
                                            />
                                            <button
                                                type="button"
                                                onClick={() =>
                                                    updateStep(index, {
                                                        ...step,
                                                        mappings: step.mappings.filter((_, i) => i !== pairIndex),
                                                    })
                                                }
                                                className="px-1.5 py-1 text-xs cursor-pointer"
                                                style={{ color: '#ef4444' }}
                                            >
                                                ×
                                            </button>
                                        </div>
                                    ))}
                                    <button
                                        type="button"
                                        onClick={() =>
                                            updateStep(index, {
                                                ...step,
                                                mappings: [...step.mappings, { source: firstCol, target: '' }],
                                            })
                                        }
                                        className="w-full px-2 py-1 border border-dashed border-border-default rounded text-xs cursor-pointer"
                                        style={{ color: '#2563eb' }}
                                    >
                                        + 添加字段映射
                                    </button>
                                </div>
                            ) : null}

                            {step.kind === 'filter' ? (
                                <div className="space-y-2">
                                    <div className="property-row flex items-center">
                                        <label className="property-label w-16 text-xs text-text-secondary">字段</label>
                                        <input
                                            list={datalistId}
                                            className="property-input flex-1 px-2 py-1 border border-border-default rounded bg-surface-card text-text-primary text-xs"
                                            value={step.field}
                                            placeholder="列名"
                                            onChange={(e) => updateStep(index, { ...step, field: e.target.value })}
                                        />
                                    </div>
                                    <div className="property-row flex items-center">
                                        <label className="property-label w-16 text-xs text-text-secondary">条件</label>
                                        <select
                                            className="property-input flex-1 px-2 py-1 border border-border-default rounded bg-surface-card text-text-primary text-xs"
                                            value={step.operator}
                                            onChange={(e) =>
                                                updateStep(index, {
                                                    ...step,
                                                    operator: e.target.value as DataTransformFilterOp,
                                                })
                                            }
                                        >
                                            <option value="equals">等于 (equals)</option>
                                            <option value="notEquals">不等于 (notEquals)</option>
                                            <option value="contains">包含 (contains)</option>
                                            <option value="gt">大于 (gt)</option>
                                            <option value="lt">小于 (lt)</option>
                                            <option value="gte">大于等于 (gte)</option>
                                            <option value="lte">小于等于 (lte)</option>
                                        </select>
                                    </div>
                                    <div className="property-row flex items-center">
                                        <label className="property-label w-16 text-xs text-text-secondary">比较值</label>
                                        <input
                                            className="property-input flex-1 px-2 py-1 border border-border-default rounded bg-surface-card text-text-primary text-xs"
                                            value={step.value}
                                            placeholder="文本或数值"
                                            onChange={(e) => updateStep(index, { ...step, value: e.target.value })}
                                        />
                                    </div>
                                </div>
                            ) : null}

                            {step.kind === 'sort' ? (
                                <div className="space-y-2">
                                    <div className="property-row flex items-center">
                                        <label className="property-label w-16 text-xs text-text-secondary">排序字段</label>
                                        <input
                                            list={datalistId}
                                            className="property-input flex-1 px-2 py-1 border border-border-default rounded bg-surface-card text-text-primary text-xs"
                                            value={step.field}
                                            placeholder="列名"
                                            onChange={(e) => updateStep(index, { ...step, field: e.target.value })}
                                        />
                                    </div>
                                    <div className="property-row flex items-center">
                                        <label className="property-label w-16 text-xs text-text-secondary">方向</label>
                                        <select
                                            className="property-input flex-1 px-2 py-1 border border-border-default rounded bg-surface-card text-text-primary text-xs"
                                            value={step.order}
                                            onChange={(e) =>
                                                updateStep(index, {
                                                    ...step,
                                                    order: e.target.value === 'asc' ? 'asc' : 'desc',
                                                })
                                            }
                                        >
                                            <option value="asc">升序 (asc)</option>
                                            <option value="desc">降序 (desc)</option>
                                        </select>
                                    </div>
                                </div>
                            ) : null}

                            {step.kind === 'limit' ? (
                                <div className="property-row flex items-center">
                                    <label className="property-label w-16 text-xs text-text-secondary">保留行数</label>
                                    <input
                                        type="number"
                                        min={1}
                                        step={1}
                                        className="property-input flex-1 px-2 py-1 border border-border-default rounded bg-surface-card text-text-primary text-xs"
                                        value={step.count}
                                        onChange={(e) => {
                                            const raw = Number(e.target.value);
                                            updateStep(index, {
                                                ...step,
                                                count: Number.isFinite(raw) ? Math.max(0, Math.floor(raw)) : 10,
                                            });
                                        }}
                                    />
                                </div>
                            ) : null}

                            {step.kind === 'compute' ? (
                                <div className="space-y-2">
                                    <div className="property-row flex items-center">
                                        <label className="property-label w-16 text-xs text-text-secondary">左字段</label>
                                        <input
                                            list={datalistId}
                                            className="property-input flex-1 px-2 py-1 border border-border-default rounded bg-surface-card text-text-primary text-xs"
                                            value={step.leftField}
                                            placeholder="数值列名"
                                            onChange={(e) => updateStep(index, { ...step, leftField: e.target.value })}
                                        />
                                    </div>
                                    <div className="property-row flex items-center">
                                        <label className="property-label w-16 text-xs text-text-secondary">运算</label>
                                        <select
                                            className="property-input flex-1 px-2 py-1 border border-border-default rounded bg-surface-card text-text-primary text-xs"
                                            value={step.operator}
                                            onChange={(e) =>
                                                updateStep(index, {
                                                    ...step,
                                                    operator: e.target.value as DataTransformComputeOp,
                                                })
                                            }
                                        >
                                            <option value="add">加 (+)</option>
                                            <option value="sub">减 (-)</option>
                                            <option value="mul">乘 (×)</option>
                                            <option value="div">除 (÷)</option>
                                        </select>
                                    </div>
                                    <div className="property-row flex items-center">
                                        <label className="property-label w-16 text-xs text-text-secondary">右值来源</label>
                                        <select
                                            className="property-input flex-1 px-2 py-1 border border-border-default rounded bg-surface-card text-text-primary text-xs"
                                            value={step.rightMode ?? 'constant'}
                                            onChange={(e) =>
                                                updateStep(index, {
                                                    ...step,
                                                    rightMode: e.target.value === 'field' ? 'field' : 'constant',
                                                })
                                            }
                                        >
                                            <option value="field">字段</option>
                                            <option value="constant">常量</option>
                                        </select>
                                    </div>
                                    {(step.rightMode ?? 'constant') === 'field' ? (
                                        <div className="property-row flex items-center">
                                            <label className="property-label w-16 text-xs text-text-secondary">右字段</label>
                                            <input
                                                list={datalistId}
                                                className="property-input flex-1 px-2 py-1 border border-border-default rounded bg-surface-card text-text-primary text-xs"
                                                value={step.rightField || ''}
                                                placeholder="数值列名"
                                                onChange={(e) => updateStep(index, { ...step, rightField: e.target.value })}
                                            />
                                        </div>
                                    ) : (
                                        <div className="property-row flex items-center">
                                            <label className="property-label w-16 text-xs text-text-secondary">常量值</label>
                                            <input
                                                type="number"
                                                className="property-input flex-1 px-2 py-1 border border-border-default rounded bg-surface-card text-text-primary text-xs"
                                                value={step.rightConstant ?? 0}
                                                onChange={(e) =>
                                                    updateStep(index, {
                                                        ...step,
                                                        rightConstant: Number(e.target.value) || 0,
                                                    })
                                                }
                                            />
                                        </div>
                                    )}
                                    <div className="property-row flex items-center">
                                        <label className="property-label w-16 text-xs text-text-secondary">输出字段</label>
                                        <input
                                            className="property-input flex-1 px-2 py-1 border border-border-default rounded bg-surface-card text-text-primary text-xs"
                                            value={step.outputField}
                                            placeholder="新列名"
                                            onChange={(e) => updateStep(index, { ...step, outputField: e.target.value })}
                                        />
                                    </div>
                                </div>
                            ) : null}

                            {step.kind === 'map-values' ? (
                                <div className="space-y-2">
                                    <div className="property-row flex items-center">
                                        <label className="property-label w-16 text-xs text-text-secondary">目标字段</label>
                                        <input
                                            list={datalistId}
                                            className="property-input flex-1 px-2 py-1 border border-border-default rounded bg-surface-card text-text-primary text-xs"
                                            value={step.field}
                                            placeholder="列名"
                                            onChange={(e) => updateStep(index, { ...step, field: e.target.value })}
                                        />
                                    </div>
                                    {Object.entries(step.mappings || {}).map(([fromVal, toVal], entryIndex, entries) => (
                                        <div key={`map-entry-${entryIndex}`} className="flex items-center gap-1.5">
                                            <input
                                                className="property-input flex-1 min-w-0 px-2 py-1 border border-border-default rounded bg-surface-card text-text-primary text-xs"
                                                value={fromVal}
                                                placeholder="原枚举值"
                                                onChange={(e) => {
                                                    const nextEntries = entries.slice();
                                                    nextEntries[entryIndex] = [e.target.value, toVal];
                                                    const nextMappings: Record<string, string> = {};
                                                    for (const [k, v] of nextEntries) {
                                                        nextMappings[k] = v;
                                                    }
                                                    updateStep(index, { ...step, mappings: nextMappings });
                                                }}
                                            />
                                            <span className="text-xs text-text-secondary">→</span>
                                            <input
                                                className="property-input flex-1 min-w-0 px-2 py-1 border border-border-default rounded bg-surface-card text-text-primary text-xs"
                                                value={toVal}
                                                placeholder="替换文本"
                                                onChange={(e) => {
                                                    updateStep(index, {
                                                        ...step,
                                                        mappings: { ...(step.mappings || {}), [fromVal]: e.target.value },
                                                    });
                                                }}
                                            />
                                            <button
                                                type="button"
                                                onClick={() => {
                                                    const nextMappings: Record<string, string> = {};
                                                    entries.forEach(([k, v], i) => {
                                                        if (i !== entryIndex) nextMappings[k] = v;
                                                    });
                                                    updateStep(index, { ...step, mappings: nextMappings });
                                                }}
                                                className="px-1.5 py-1 text-xs cursor-pointer"
                                                style={{ color: '#ef4444' }}
                                            >
                                                ×
                                            </button>
                                        </div>
                                    ))}
                                    <button
                                        type="button"
                                        onClick={() => {
                                            const existing = step.mappings || {};
                                            let nextKey = '';
                                            let suffix = 1;
                                            while (Object.prototype.hasOwnProperty.call(existing, nextKey)) {
                                                nextKey = `CODE_${suffix}`;
                                                suffix += 1;
                                            }
                                            updateStep(index, {
                                                ...step,
                                                mappings: { ...existing, [nextKey]: '' },
                                            });
                                        }}
                                        className="w-full px-2 py-1 border border-dashed border-border-default rounded text-xs cursor-pointer"
                                        style={{ color: '#2563eb' }}
                                    >
                                        + 添加枚举映射
                                    </button>
                                    <div className="property-row flex items-center">
                                        <label className="property-label w-16 text-xs text-text-secondary">默认值</label>
                                        <input
                                            className="property-input flex-1 px-2 py-1 border border-border-default rounded bg-surface-card text-text-primary text-xs"
                                            value={step.defaultValue ?? ''}
                                            placeholder="未匹配时使用（留空保持原值）"
                                            onChange={(e) =>
                                                updateStep(index, {
                                                    ...step,
                                                    defaultValue: e.target.value === '' ? undefined : e.target.value,
                                                })
                                            }
                                        />
                                    </div>
                                </div>
                            ) : null}
                        </div>
                    ))}

                    <div className="flex flex-wrap gap-1.5 mt-2">
                        {(['fieldMap', 'filter', 'sort', 'limit', 'compute', 'map-values'] as const).map((kind) => (
                            <button
                                key={kind}
                                type="button"
                                onClick={() => addStep(kind)}
                                className="inline-flex items-center gap-1 px-2 py-1 border border-border-default rounded bg-surface-card text-xs cursor-pointer hover:border-brand"
                                style={{ color: '#2563eb' }}
                            >
                                <Plus size={11} aria-hidden="true" />
                                {STEP_KIND_LABELS[kind]}
                            </button>
                        ))}
                    </div>
                </div>
            ) : null}
        </div>
    );
}
