import { toast } from 'sonner';
import type { DataSourceConfig, ScreenComponent } from '../../types';
import { CardSourceColumnBindingsEditor } from './CardSourceColumnBindingsEditor';
import { ColorPickerInput } from './ColorPickerInput';
import { resolveDataSourceType } from './helpers';
import type { ColumnEntry } from './types';

/** table 专用属性面板，支持动态列选择和样式配置 */
export function TableConfig({ component, onChange }: {
    component: ScreenComponent;
    onChange: (key: string, value: unknown) => void;
}) {
    const { config, dataSource } = component;

    const sourceCols = config._sourceColumns as Array<{ name: string; displayName: string }> ?? [];
    const columns = config.columns as ColumnEntry[] | undefined;
    const hasDynamicSource = resolveDataSourceType(dataSource as DataSourceConfig | undefined) !== 'static';

    const staticHeaders = config.header as string[] || [];
    const columnAlias = config.columnAlias as Record<string, string> || {};

    return (
        <>
            <div className="property-row flex items-center mb-3">
                <label className="property-label w-20 text-xs text-text-secondary">字号</label>
                <input
                    type="number"
                    className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                    min={10}
                    max={24}
                    value={(config.fontSize as number) || 13}
                    onChange={(e) => onChange('fontSize', Number(e.target.value))}
                />
            </div>
            <div className="property-row flex items-center mb-3">
                <label className="property-label w-20 text-xs text-text-secondary">表头字号</label>
                <input
                    type="number"
                    className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                    min={10}
                    max={36}
                    value={(config.headerFontSize as number) || (config.fontSize as number) || 13}
                    onChange={(e) => onChange('headerFontSize', Number(e.target.value))}
                />
            </div>
            <div className="property-row flex items-center mb-3">
                <label className="property-label w-20 text-xs text-text-secondary">表头行高</label>
                <input
                    type="number"
                    className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                    min={24}
                    max={200}
                    placeholder="自适应"
                    value={typeof config.headerRowHeight === 'number' ? config.headerRowHeight : ''}
                    onChange={(e) => onChange('headerRowHeight', e.target.value ? Number(e.target.value) : undefined)}
                />
            </div>
            <div className="property-row flex items-center mb-3">
                <label className="property-label w-20 text-xs text-text-secondary">行高</label>
                <input
                    type="number"
                    className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                    min={24}
                    max={300}
                    placeholder="自适应"
                    value={typeof config.rowHeight === 'number' ? config.rowHeight : ''}
                    onChange={(e) => onChange('rowHeight', e.target.value ? Number(e.target.value) : undefined)}
                />
            </div>
            <div className="property-row flex items-center mb-3">
                <label className="property-label w-20 text-xs text-text-secondary">自动换行</label>
                <input
                    type="checkbox"
                    checked={config.wrapText !== false}
                    onChange={(e) => onChange('wrapText', e.target.checked)}
                />
            </div>
            <div className="property-row flex items-center mb-3">
                <label className="property-label w-20 text-xs text-text-secondary">表头对齐</label>
                <select
                    className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                    value={(config.headerAlign as string) || ''}
                    onChange={(e) => onChange('headerAlign', e.target.value || undefined)}
                >
                    <option value="">跟随列对齐</option>
                    <option value="left">左对齐</option>
                    <option value="center">居中</option>
                    <option value="right">右对齐</option>
                </select>
            </div>
            <div className="property-row flex items-center mb-3">
                <label className="property-label w-20 text-xs text-text-secondary">表头颜色</label>
                <ColorPickerInput
                    value={(config.headerColor as string) || '#e5e7eb'}
                    fallback="#e5e7eb"
                    onChange={(value) => onChange('headerColor', value)}
                    ariaLabel="表头颜色"
                />
            </div>
            <div className="property-row flex items-center mb-3">
                <label className="property-label w-20 text-xs text-text-secondary">表头背景</label>
                <ColorPickerInput
                    value={(config.headerBackground as string) || '#64748b'}
                    fallback="#64748b"
                    onChange={(value) => onChange('headerBackground', value)}
                    ariaLabel="表头背景"
                />
            </div>
            <div className="property-row flex items-center mb-3">
                <label className="property-label w-20 text-xs text-text-secondary">正文颜色</label>
                <ColorPickerInput
                    value={(config.bodyColor as string) || '#d1d5db'}
                    fallback="#d1d5db"
                    onChange={(value) => onChange('bodyColor', value)}
                    ariaLabel="正文颜色"
                />
            </div>
            <div className="property-row flex items-center mb-3">
                <label className="property-label w-20 text-xs text-text-secondary">边框颜色</label>
                <ColorPickerInput
                    value={(config.borderColor as string) || '#94a3b8'}
                    fallback="#94a3b8"
                    onChange={(value) => onChange('borderColor', value)}
                    ariaLabel="边框颜色"
                />
            </div>
            <div className="property-row flex items-center mb-3">
                <label className="property-label w-20 text-xs text-text-secondary">启用排序</label>
                <input
                    type="checkbox"
                    checked={config.enableSort !== false}
                    onChange={(e) => onChange('enableSort', e.target.checked)}
                />
            </div>
            <div className="property-row flex items-center mb-3">
                <label className="property-label w-20 text-xs text-text-secondary">分页</label>
                <input
                    type="checkbox"
                    checked={config.enablePagination === true}
                    onChange={(e) => onChange('enablePagination', e.target.checked)}
                />
            </div>
            {config.enablePagination === true && (
                <div className="property-row flex items-center mb-3">
                    <label className="property-label w-20 text-xs text-text-secondary">每页条数</label>
                    <input
                        type="number"
                        className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                        min={1}
                        max={200}
                        value={(config.pageSize as number) || 10}
                        onChange={(e) => onChange('pageSize', Number(e.target.value))}
                    />
                </div>
            )}
            <div className="property-row flex items-center mb-3">
                <label className="property-label w-20 text-xs text-text-secondary">冻结表头</label>
                <input
                    type="checkbox"
                    checked={config.freezeHeader !== false}
                    onChange={(e) => onChange('freezeHeader', e.target.checked)}
                />
            </div>
            <div className="property-row flex items-center mb-3">
                <label className="property-label w-20 text-xs text-text-secondary">冻结首列</label>
                <input
                    type="checkbox"
                    checked={config.freezeFirstColumn === true}
                    onChange={(e) => onChange('freezeFirstColumn', e.target.checked)}
                />
            </div>
            <div className="property-row flex items-center mb-3">
                <label className="property-label w-20 text-xs text-text-secondary">条件格式(JSON)</label>
                <textarea
                    className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                    rows={4}
                    defaultValue={JSON.stringify((config.conditionalRules as unknown[]) || [], null, 2)}
                    onBlur={(e) => {
                        const raw = e.target.value.trim();
                        if (!raw) {
                            onChange('conditionalRules', []);
                            return;
                        }
                        try {
                            const parsed = JSON.parse(raw);
                            onChange('conditionalRules', Array.isArray(parsed) ? parsed : []);
                        } catch {
                            toast.error('条件格式 JSON 解析失败');
                        }
                    }}
                    placeholder='[{"scope":"row","columnKey":"amount","operator":">","value":100,"background":"#ef4444"}]'
                />
            </div>
            <div style={{ fontSize: 13, opacity: 0.75, marginTop: -2, marginBottom: 8, lineHeight: 1.5 }}>
                支持按 `columnIndex`、`columnKey` 或 `columnTitle` 匹配列；增加 `scope:"row"` 可按该列值给整行着色。
            </div>

            {hasDynamicSource && sourceCols.length === 0 && (
                <div style={{ fontSize: 13, color: 'var(--color-text-secondary)', marginTop: 8, padding: '4px 0' }}>
                    等待数据源加载列信息…
                </div>
            )}

            {hasDynamicSource && sourceCols.length > 0 && (
                <CardSourceColumnBindingsEditor
                    title="字段绑定 (来自数据源)"
                    sourceCols={sourceCols}
                    columns={columns}
                    defaultAlign="left"
                    onColumnsChange={(value) => onChange('columns', value)}
                />
            )}

            {!hasDynamicSource && staticHeaders.length > 0 && (
                <>
                    <div style={{ fontSize: 13, color: 'var(--color-text-secondary)', marginTop: 8, marginBottom: 4 }}>
                        表头别名
                    </div>
                    {staticHeaders.map((h, i) => (
                        <div className="property-row flex items-center mb-3" key={i}>
                            <label className="property-label w-20 text-xs text-text-secondary" title={h}>列{i + 1}</label>
                            <input
                                type="text"
                                className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                                placeholder={h}
                                value={columnAlias[String(i)] || ''}
                                onChange={(e) => {
                                    const newAlias = { ...columnAlias };
                                    if (e.target.value) {
                                        newAlias[String(i)] = e.target.value;
                                    } else {
                                        delete newAlias[String(i)];
                                    }
                                    onChange('columnAlias', newAlias);
                                }}
                            />
                        </div>
                    ))}
                </>
            )}

            {/* Table 样式增强 */}
            <div className="text-xs text-text-secondary mb-1">样式</div>
            <div className="property-row flex items-center mb-3">
                <label className="property-label w-20 text-xs text-text-secondary">表头背景</label>
                <ColorPickerInput value={(config.headerBackground as string) || '#112238'} fallback="#112238" onChange={(value) => onChange('headerBackground', value)} ariaLabel="表头背景" />
            </div>
            <div className="property-row flex items-center mb-3">
                <label className="property-label w-20 text-xs text-text-secondary">行背景</label>
                <ColorPickerInput value={(config.bodyBackground as string) || '#0d1b2d'} fallback="#0d1b2d" onChange={(value) => onChange('bodyBackground', value)} ariaLabel="行背景" />
            </div>
            <div className="property-row flex items-center mb-3">
                <label className="property-label w-20 text-xs text-text-secondary">交替行背景</label>
                <ColorPickerInput value={(config.oddRowBackground as string) || '#10233a'} fallback="#10233a" onChange={(value) => onChange('oddRowBackground', value)} ariaLabel="交替行背景" />
            </div>
            <div className="property-row flex items-center mb-3">
                <label className="property-label w-20 text-xs text-text-secondary">文字颜色</label>
                <ColorPickerInput value={(config.bodyColor as string) || '#c8ddf5'} fallback="#c8ddf5" onChange={(value) => onChange('bodyColor', value)} ariaLabel="文字颜色" />
            </div>
            <div className="property-row flex items-center mb-3">
                <label className="property-label w-20 text-xs text-text-secondary">边框颜色</label>
                <ColorPickerInput value={(config.borderColor as string) || '#1e3a5f'} fallback="#1e3a5f" onChange={(value) => onChange('borderColor', value)} ariaLabel="边框颜色" />
            </div>
        </>
    );
}
