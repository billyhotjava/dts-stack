import { useMemo, useState } from 'react';
import { Popconfirm } from 'antd';
import { useScreen } from '../../ScreenContext';
import { detectInteractionCycles } from '../../interactionGraph';
import type { ScreenComponent, ScreenConfig, ScreenGlobalVariable } from '../../types';
import { findVariableReferences } from '../../variableReferences';
import { GlobalVariableManager } from '../GlobalVariableManager';

const VARIABLE_KEY_PATTERN = /^[A-Za-z_][A-Za-z0-9_:.-]{0,63}$/;
const TYPE_LABELS: Record<ScreenGlobalVariable['type'], string> = { string: '文本', number: '数字', date: '日期' };
const inputClass = 'property-input min-w-0 px-2 py-1 border rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand';

/** Components of every page, the page being edited taking precedence over its saved copy. */
function allComponents(config: ScreenConfig): ScreenComponent[] {
    const current = new Set(config.components.map((component) => component.id));
    return [
        ...config.components,
        ...(config.pages ?? []).flatMap((page) => page.components.filter((component) => !current.has(component.id))),
    ];
}

/** Variable key -> names of the components that use it. */
export function collectVariableUsage(components: ScreenComponent[]): Map<string, string[]> {
    const usage = new Map<string, string[]>();
    for (const component of components) {
        for (const key of findVariableReferences(component)) {
            usage.set(key, [...(usage.get(key) ?? []), component.name || component.id]);
        }
    }
    return usage;
}

export function nextVariableKey(variables: ScreenGlobalVariable[]): string {
    const keys = new Set(variables.map((item) => item.key));
    let index = variables.length + 1;
    while (keys.has(`var_${index}`)) index += 1;
    return `var_${index}`;
}

export function GlobalVariableSection() {
    const { state, updateConfig, editorReadonly } = useScreen();
    const { config } = state;
    const variables = config.globalVariables ?? [];
    const [managerOpen, setManagerOpen] = useState(false);
    const components = useMemo(() => allComponents(config), [config]);
    const usage = useMemo(() => collectVariableUsage(components), [components]);

    const save = (next: ScreenGlobalVariable[]) => updateConfig({ globalVariables: next });
    const update = (index: number, patch: Partial<ScreenGlobalVariable>) =>
        save(variables.map((item, i) => (i === index ? { ...item, ...patch } : item)));
    const add = () => {
        const key = nextVariableKey(variables);
        save([...variables, { key, label: `变量${variables.length + 1}`, type: 'string', defaultValue: '' }]);
    };
    const undeclared = [...usage.keys()].filter((key) => !variables.some((item) => item.key === key));

    return (
        <div className="property-section py-3 border-b border-border-default" data-testid="analytics-screen-global-variables">
            <div className="flex flex-wrap items-center justify-between gap-1.5 mb-2">
                <div className="property-section-title whitespace-nowrap text-xs font-semibold text-text-secondary uppercase tracking-wide">
                    全局变量（{variables.length}）
                </div>
                <div className="flex shrink-0 gap-1.5 whitespace-nowrap">
                    <button type="button" className="property-btn-small" disabled={editorReadonly} onClick={add}>+ 添加</button>
                    <button type="button" className="property-btn-small" disabled={editorReadonly} onClick={() => setManagerOpen(true)}>
                        变量中心
                    </button>
                </div>
            </div>
            <p className="text-[11px] leading-5 text-text-secondary mb-2">
                全大屏共享。筛选器、联动和数据源参数写入或读取变量，文本和提示框中可用 {'{{变量Key}}'} 引用。
            </p>
            {variables.length === 0 && <div className="text-xs text-text-secondary py-2">暂无全局变量</div>}
            {variables.map((item, index) => {
                const key = (item.key || '').trim();
                const users = usage.get(key) ?? [];
                const duplicate = !!key && variables.some((other, i) => i !== index && (other.key || '').trim() === key);
                const invalid = !VARIABLE_KEY_PATTERN.test(key) || duplicate;
                return (
                    // biome-ignore lint/suspicious/noArrayIndexKey: the row edits its own key; keying by it would remount the input on every keystroke
                    <div key={index} className="global-variable-row mb-2 rounded border border-border-default p-2" data-testid="analytics-screen-global-variable-row">
                        <div className="grid grid-cols-2 gap-1.5 mb-1.5">
                            <input
                                className={inputClass}
                                aria-label="变量Key"
                                value={item.key}
                                disabled={editorReadonly}
                                readOnly={users.length > 0}
                                title={users.length > 0 ? '变量已被引用，Key 不能直接修改；请先解除引用' : '字母或下划线开头'}
                                style={{ borderColor: invalid ? '#ef4444' : undefined }}
                                onChange={(e) => update(index, { key: e.target.value })}
                            />
                            <input
                                className={inputClass}
                                aria-label="变量名称"
                                placeholder="显示名称"
                                value={item.label}
                                disabled={editorReadonly}
                                onChange={(e) => update(index, { label: e.target.value })}
                            />
                            <select
                                className={inputClass}
                                aria-label="变量类型"
                                value={item.type || 'string'}
                                disabled={editorReadonly}
                                onChange={(e) => update(index, { type: e.target.value as ScreenGlobalVariable['type'] })}
                            >
                                {Object.entries(TYPE_LABELS).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
                            </select>
                            <input
                                className={inputClass}
                                aria-label="变量默认值"
                                placeholder="默认值"
                                type={item.type === 'number' ? 'number' : item.type === 'date' ? 'date' : 'text'}
                                value={item.defaultValue ?? ''}
                                disabled={editorReadonly}
                                onChange={(e) => update(index, { defaultValue: e.target.value })}
                            />
                        </div>
                        <div className="flex items-center justify-between text-[11px] text-text-secondary">
                            <span title={users.join('、')}>
                                {invalid ? <span style={{ color: '#ef4444' }}>{duplicate ? 'Key 重复' : 'Key 格式不正确'}</span>
                                    : users.length > 0 ? `被 ${users.length} 个组件引用` : '未被引用'}
                            </span>
                            <Popconfirm
                                title={users.length > 0 ? `仍有 ${users.length} 个组件引用该变量，删除后这些引用将失效。确定删除？` : '确定删除该变量？'}
                                okText="删除"
                                cancelText="取消"
                                disabled={editorReadonly}
                                onConfirm={() => save(variables.filter((_, i) => i !== index))}
                            >
                                <button type="button" className="property-btn-small" disabled={editorReadonly}>删除</button>
                            </Popconfirm>
                        </div>
                    </div>
                );
            })}
            {undeclared.length > 0 && (
                <div className="flex items-start justify-between gap-2 text-[11px] leading-5 mt-1" style={{ color: '#f59e0b' }}>
                    <span>组件使用了未登记的变量：{undeclared.join('、')}</span>
                    <button
                        type="button"
                        className="property-btn-small shrink-0"
                        disabled={editorReadonly}
                        onClick={() => save([...variables, ...undeclared.map((key) => ({ key, label: key, type: 'string' as const, defaultValue: '' }))])}
                    >
                        一键登记
                    </button>
                </div>
            )}
            {managerOpen && !editorReadonly && (
                <GlobalVariableManager
                    open
                    variables={variables}
                    cycleWarnings={detectInteractionCycles(config)}
                    components={components}
                    onChange={save}
                    onClose={() => setManagerOpen(false)}
                />
            )}
        </div>
    );
}
